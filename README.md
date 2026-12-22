# PL-Med Telefon

Aplikacja na telefon z Androidem (8.0+, docelowo 14+) dla systemu PL-Med w sieci lokalnej kliniki:

- **click-to-call** — PL-Med zleca telefonowi wybranie numeru (`POST /api/v1/calls`),
- **numer dzwoniącego** — zdarzenia rozmów (`GET /api/v1/events`) z numerem i czasem,
- **rejestr połączeń** telefonu (`GET /api/v1/calls/log`).

Serwer HTTP na porcie 8084 (Basic: login `plmed`, hasło z ekranu aplikacji). Kontrakt API:
`__WIEDZA\30_KONTRAKTY\KONTRAKT_PLMed_Telefon_API.md` w repozytorium PL-Med.
Numery i zdarzenia są trzymane tylko w pamięci — aplikacja nie zapisuje ich na dysk, nie loguje
i nigdzie nie wysyła. Bez nagrywania rozmów.

Skrypt testowy (Windows PowerShell 5.1): `tools\test_telefon.ps1`.

Fork projektu CallGate (capcom6, Apache 2.0) — zob. `NOTICE.md` i `UPSTREAM.md`.
