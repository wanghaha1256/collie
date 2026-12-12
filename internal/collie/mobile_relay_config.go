package collie

import (
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"os"
	"strings"
)

// Preserve legacy, operator-owned fields across both Hub settings writers.
// Explicit startup overrides must never replace them. Keep them out of the
// editable Settings struct so a Web settings POST cannot retarget the tunnel.
const saveHubSettingsSQL = `INSERT INTO kv(k,v) VALUES('settings',?)
 ON CONFLICT(k) DO UPDATE SET v=CASE
 WHEN instr(kv.v,'"relay_')=0 OR NOT json_valid(kv.v) THEN excluded.v
 ELSE json_patch(excluded.v, json_object(
  'relay_enabled',kv.v->'$.relay_enabled',
  'relay_url',kv.v->'$.relay_url',
  'relay_insecure_tls',kv.v->'$.relay_insecure_tls')) END`

type relaySecretStore interface {
	GetKey(kind, key string) string
}

// Only the required legacy slot is decoded. Do not initialize, chmod, or
// rewrite the old SecretStore, and never search another data directory.
type legacyRelayFile struct {
	Relay struct {
		Secret string `json:"secret"`
	} `json:"relay"`
}

func (f *legacyRelayFile) GetKey(kind, key string) string {
	if kind == "relay" && key == "secret" {
		return f.Relay.Secret
	}
	return ""
}

var errRelayStore = errors.New("legacy relay enabled but private SecretStore is missing, unsafe or unreadable")

func openRelaySecrets(dir string) (relaySecretStore, error) {
	root, err := os.OpenRoot(dir)
	if err != nil {
		return nil, errRelayStore
	}
	defer root.Close()
	const name = "secrets.json"
	info, err := root.Lstat(name)
	if err != nil || !info.Mode().IsRegular() || info.Mode().Perm()&0077 != 0 {
		return nil, errRelayStore
	}
	f, err := root.Open(name)
	if err != nil {
		return nil, errRelayStore
	}
	defer f.Close()
	actual, err := f.Stat()
	if err != nil || !os.SameFile(info, actual) || actual.Mode().Perm()&0077 != 0 {
		return nil, errRelayStore
	}
	var data legacyRelayFile
	dec := json.NewDecoder(f)
	if dec.Decode(&data) != nil || dec.Decode(new(any)) != io.EOF {
		return nil, errRelayStore
	}
	return &data, nil
}

type relayOverride struct {
	explicit    bool
	url, secret string
}

// Treat the URL and its credential as one configuration. Never forward a
// stored secret to an explicitly supplied endpoint, or the reverse.
func resolveMobileRelay(db *sql.DB, dir string, over relayOverride, open func(string) (relaySecretStore, error)) (*mobileRelay, string, error) {
	if over.explicit {
		m, err := parseMobileRelay(over.url, over.secret)
		if err != nil {
			return nil, "", err
		}
		return m, over.secret, nil
	}
	var raw []byte
	err := db.QueryRow("SELECT v FROM kv WHERE k='settings'").Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, "", nil
	}
	var cfg struct {
		Enabled  bool   `json:"relay_enabled"`
		URL      string `json:"relay_url"`
		Insecure bool   `json:"relay_insecure_tls"`
	}
	if err != nil || json.Unmarshal(raw, &cfg) != nil {
		return nil, "", errors.New("cannot read legacy relay settings")
	}
	if !cfg.Enabled {
		return nil, "", nil
	}
	if cfg.Insecure {
		return nil, "", errors.New("legacy relay disables TLS verification; configure a verified HTTPS endpoint")
	}
	store, err := open(dir)
	if err != nil || store == nil {
		return nil, "", errRelayStore
	}
	secret := strings.TrimSpace(store.GetKey("relay", "secret"))
	if secret == "" {
		return nil, "", errRelayStore
	}
	m, err := parseMobileRelay(strings.TrimSpace(cfg.URL), secret)
	if err != nil {
		return nil, "", err
	}
	return m, secret, nil
}
