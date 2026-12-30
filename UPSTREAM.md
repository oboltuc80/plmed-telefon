# Upstream

Ten projekt jest forkiem [call-gate-app/android-app](https://github.com/call-gate-app/android-app)
(CallGate, autor capcom6), rozwijanym jako **PL-Med Telefon**.

| | |
|---|---|
| Repozytorium upstream | https://github.com/call-gate-app/android-app |
| Punkt rozgałęzienia | commit `01416878018a00134efd18a75e1b84d064c6bd92` (2026-12-17, gałąź `master`) |
| Data forka | 2026-12-22 |
| Licencja upstream | Apache License 2.0 (plik `LICENSE`) |

## Zmiany względem upstream (Apache 2.0, sekcja 4b)

- Tożsamość: pakiet i `applicationId` `pl.plmed.telefon`, nazwa „PL-Med Telefon”, `minSdk 26`,
  `targetSdk` / `compileSdk` 34, ikony z logotypu PL-Med.
- Usunięte: webhooki (z bazą Room i WorkManagerem), USSD, odczyt publicznego adresu IP
  (zapytanie do internetu), rozłączanie (`DELETE /calls`) i odczyt rozmowy z własnym numerem
  (`line1Number`), ekrany ustawień, workflow GitHub Actions upstreamu.
- Dzwonienie przez `TelecomManager.placeCall` zamiast `startActivity(ACTION_CALL)` (działa z tła).
- Nowy automat stanów rozmowy (`CallTracker`), zdarzenia z numerem dzwoniącego, odczyt rejestru
  połączeń, API zgodne z kontraktem PL-Med (`/status`, `/events`, `/calls`, `/calls/log`).
- Parowanie z PL-Med kodem QR (T1c): skaner ZXing (`com.journeyapps:zxing-android-embedded`,
  `com.google.zxing:core`, Apache 2.0), uprawnienie do aparatu, hasło zmieniane w działającej usłudze.
- Jeden ekran po polsku, skrypt testowy `tools/test_telefon.ps1`, workflow `plmed-build.yml`.

Zmiany nie są przeznaczone do włączenia z powrotem do upstream: API różni się od API CallGate.

## Aktualizacja z upstream

```
git remote add upstream https://github.com/call-gate-app/android-app.git   # jednorazowo
git fetch upstream
git merge <commit upstream>
```

Po każdym merge zaktualizować tabelę powyżej (commit i data).
