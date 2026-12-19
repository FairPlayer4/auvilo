// Erzeugt Testvektoren für den X-Wing-Umschlag der App (B3-9, Backend-Frage 5 (b)):
// Go verschlüsselt mit crypto/hpke, die App entschlüsselt sie auf dem Emulator mit
// Tink (TinkXwingTest). So prüft ein unabhängiges Verfahren, dass Tink wirklich
// X-Wing spricht und nicht nur mit sich selbst zusammenpasst.
//
// Ciphersuite wie TinkXwing.PARAMETERS: KEM MLKEM768-X25519 (X-Wing, 0x647a),
// KDF HKDF-SHA256, AEAD ChaCha20-Poly1305, Modus Base, ohne zusätzliche Daten.
//
// Der private Schlüssel ist ein Testschlüssel: Sein Seed ist SHA-256 über einen
// festen Text, er schützt nichts. Die Chiffrate wechseln bei jedem Lauf (zufälliger
// Einmalschlüssel); neu erzeugen ist also erlaubt und ändert nur die Datei.
//
// Aufruf aus dem Repo (Git Bash, Docker; Go-Version wie im Backend, server/go.mod):
//
//	tools/xwing-vektoren/erzeugen.sh
package main

import (
	"bytes"
	"crypto/hpke"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"runtime"
)

// fall ist ein Testvektor: Klartext und info gehen hinein, chiffrat (enc || ct)
// kommt heraus, wie Tink es ohne seinen 5-Byte-Präfix erwartet.
type fall struct {
	Name     string `json:"name"`
	Info     string `json:"info"`
	Klartext string `json:"klartext"`
	Chiffrat string `json:"chiffrat"`
}

type vektoren struct {
	Quelle      string `json:"quelle"`
	KemID       uint16 `json:"kem_id"`
	KdfID       uint16 `json:"kdf_id"`
	AeadID      uint16 `json:"aead_id"`
	Privat      string `json:"privat"`
	Oeffentlich string `json:"oeffentlich"`
	Faelle      []fall `json:"faelle"`
}

func main() {
	if len(os.Args) != 2 {
		fmt.Fprintln(os.Stderr, "Aufruf: xwing-vektoren <ausgabe.json>")
		os.Exit(2)
	}
	if err := erzeugen(os.Args[1]); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func erzeugen(pfad string) error {
	kem := hpke.MLKEM768X25519()
	kdf := hpke.HKDFSHA256()
	aead := hpke.ChaCha20Poly1305()

	seed := sha256.Sum256([]byte("avlreminder: X-Wing-Testschlüssel, schützt nichts"))
	privat, err := kem.NewPrivateKey(seed[:])
	if err != nil {
		return fmt.Errorf("Schlüssel: %w", err)
	}
	privatBytes, err := privat.Bytes()
	if err != nil {
		return err
	}
	// X-Wing speichert den privaten Schlüssel als 32-Byte-Seed (wie Tink).
	if !bytes.Equal(privatBytes, seed[:]) {
		return fmt.Errorf("privater Schlüssel ist nicht der Seed")
	}

	lang := bytes.Repeat([]byte("Einkaufsliste "), 80)
	eingaben := []struct {
		name           string
		info, klartext []byte
	}{
		// So sieht ein Umschlag aus: 32 Bytes Freigabe-Schlüssel, info mit Zweck,
		// Freigabe, Version und Empfänger (Umschlaege.info im Backend).
		{"Umschlag mit Freigabe-Schlüssel", []byte("avlreminder/umschlag/v2\nf0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0\n1\nkonto-b"), bytes.Repeat([]byte{0x5a}, 32)},
		{"leere info", nil, []byte("kurz")},
		{"langer Klartext", []byte("info"), lang},
	}

	v := vektoren{
		Quelle:      "Go crypto/hpke (" + runtime.Version() + "), MLKEM768X25519 + HKDFSHA256 + ChaCha20Poly1305",
		KemID:       kem.ID(),
		KdfID:       kdf.ID(),
		AeadID:      aead.ID(),
		Privat:      hex.EncodeToString(privatBytes),
		Oeffentlich: hex.EncodeToString(privat.PublicKey().Bytes()),
	}
	for _, e := range eingaben {
		c, err := hpke.Seal(privat.PublicKey(), kdf, aead, e.info, e.klartext)
		if err != nil {
			return fmt.Errorf("%s: %w", e.name, err)
		}
		// Gegenprobe in Go selbst, bevor die App es versucht.
		zurueck, err := hpke.Open(privat, kdf, aead, e.info, c)
		if err != nil || !bytes.Equal(zurueck, e.klartext) {
			return fmt.Errorf("%s: Go öffnet das eigene Chiffrat nicht (%v)", e.name, err)
		}
		v.Faelle = append(v.Faelle, fall{
			Name:     e.name,
			Info:     hex.EncodeToString(e.info),
			Klartext: hex.EncodeToString(e.klartext),
			Chiffrat: hex.EncodeToString(c),
		})
	}

	daten, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(pfad, append(daten, '\n'), 0o644)
}
