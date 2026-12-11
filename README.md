# Statusplattformen – backend

## Hvorfor finnes løsningen?

Statusplattformen gir en samlet oversikt over driftsstatusen til NAVs tjenester.
Den gjør det enklere å se hva som fungerer, hvor det er problemer, og hvilke
tjenester og komponenter som henger sammen.

Backend er datagrunnlaget for denne oversikten: den tar imot statusmeldinger,
lagrer dem og leverer informasjonen til nettsiden. Selve visningen ligger i
frontend, som er et eget prosjekt.

## Hvordan fungerer det?

1. **Backend får beskjed om hvordan tjenestene fungerer.** Et eget program sjekker
   tjenestene jevnlig og sender resultatene til backend. Dette programmet kalles
   en poller og kjører utenfor backend. Backend kan også ta imot én statusmelding om gangen.
2. **Informasjonen lagres i databasen.** Backend lagrer statusen for hver tjeneste
   i PostgreSQL. Den tar også vare på tidligere meldinger og statusendringer,
   slik at man kan se hvordan tjenesten fungerer nå, og når det har vært problemer.
3. **Backend lager en samlet oversikt.** Den henter den siste kjente statusen for
   tjenestene og grupperer dem i områder på en oversiktsside, kalt et dashbord.
   Statusen for et område følger tjenesten som har størst problemer.
   Backend gir i tillegg informasjon om hvilke tjenester som er avhengige av
   hverandre, åpningstider, driftsmeldinger og planlagt vedlikehold.
4. **Nettsiden viser oversikten, og abonnenter kan få beskjed.** Nettsiden henter
   informasjonen fra backend gjennom API-et under `/rest` og viser den til brukeren.
   Når polleren melder om en statusendring, gjør backend klar e-postvarsler til dem
   som abonnerer på tjenesten. En egen jobb sender ut varslene.

For eksempel: Hvis polleren melder at en tjeneste ikke fungerer, lagrer backend
den nye statusen. Neste gang nettsiden henter oversikten, vises problemet på både
tjenesten og området den tilhører. De som abonnerer på tjenesten, kan få en e-post
og slipper å følge med på nettsiden hele tiden.

## Hvor finner jeg koden?

Backend er skrevet i Java 21 og bygget med Maven.

| Modul | Ansvar |
| --- | --- |
| `api` | REST-endepunkter og logikken som setter sammen svar til frontend. |
| `core` | Datamodeller, databasespørringer og Flyway-migreringer. |
| `jobs` | Bakgrunnsjobber for åpningstider, e-postvarsler og opprydding av engangskoder. |
| `infrastructure` | Innlogging, tilgangskontroll og håndtering av webforespørsler. |
| `config` | Konfigurasjon fra miljøvariabler. |
| `server` | Starter Jetty-serveren og kobler API, database og bakgrunnsjobber sammen. |

Et godt sted å begynne er [DashboardControllerHelper](api/src/main/java/no/nav/statusplattform/api/Helpers/DashboardControllerHelper.java)
for å se hvordan oversikten bygges, og [RecordControllerHelper](api/src/main/java/no/nav/statusplattform/api/Helpers/RecordControllerHelper.java)
for å se hvordan innkommende status behandles.

## Tilgangskontroll

Backend har ingen ingress i NAIS, verken i produksjon eller utviklingsmiljøet.
Tilgang går via intern service og den eksplisitte listen i `accessPolicy.inbound`:
frontend-appen `portal`, `statuspoll`, `promstatusproxy` og
`statusplattform-nais-operator`. Andre apper må ikke legges til uten et konkret behov.

Frontend må bruke serverproxy/BFF og kalle `http://portalserver` i samme namespace
og cluster, ikke den tidligere offentlige API-adressen. Nettleseren skal bare
kalle frontend. Frontendens outbound-policy må også tillate `portalserver` i
namespace `navdig`. Klienter i andre cluster må bruke en støttet privat
forbindelse; en inbound-regel alene erstatter ikke den fjernede ingressadressen.
Koordiner klientenes adresser og nettverkstilgang før backend deployes.
Dette stenger også direkte ekstern tilgang til Swagger og `/doc`.

Swagger og `/doc` registreres ikke når `ENV=prod`. I andre miljøer og lokalt er
dokumentasjonen tilgjengelig uten token for klienter med nettverkstilgang.
Lesing av offentlige statusdata krever ikke token
for klienter som allerede har nettverkstilgang. TeamKatalog-endepunktene under
`/rest/teams` inneholder ansattinformasjon og krever alltid token. Administrative
skriveoperasjoner krever API-nøkkel eller et signert Azure-token med riktig issuer,
gyldighetstid og backendens `AZURE_APP_CLIENT_ID` som audience. Brukertoken må ha
scope `defaultaccess`; maskintoken må ha rollen `access_as_application`.
Token kan sendes som `Authorization: Bearer <token>`; det eksisterende
JSON-formatet med `access_token` i Authorization-headeren støttes fortsatt.

Anonyme lesere får ikke interne tekstfelt eller driftsmeldinger merket for
NAV-ansatte, heller ikke gjennom dashbord eller tjenestefiltrering. Frontend må
sende autentisering også ved lesing dersom interne meldinger skal vises.
Autentiserte svar lagres ikke i delte cacher. E-postvarsler bruker bare offentlig
meldingstekst og sender ikke meldinger merket for NAV-ansatte.

Abonnementsrutene bruker egne eierskapsbevis. Frontend må først sende e-post og
kode til `POST /rest/Subscription/VerifyOtp`. Svaret inneholder `verificationToken`,
som sendes sammen med `email` og `serviceIds` til `POST /rest/Subscription`.
Beviset gjelder bare den verifiserte e-postadressen, kan brukes én gang og utløper
ti minutter etter at OTP-koden ble opprettet. Dette kreves også for eksisterende
abonnementer. `isInternal` fra klienten gir ingen særtilgang; alle nye abonnementer
må verifiseres med OTP. Frontend må oppdateres til denne kontrakten ved utrulling.
Videre lesing, endring og avmelding bruker abonnementets `unsubscribeToken`.

## Feilsvar fra API-et

Feilsvar under `/rest` er JSON med `status`, `message` og `requestId`. Samme
forespørsels-ID returneres i `X-Request-ID` og logges ved uventede serverfeil.
SQL, stacktracer og interne unntaksmeldinger sendes ikke til klienten.

| HTTP-status | Betydning |
| --- | --- |
| `400` | Ugyldig JSON, ugyldige/manglende felt eller ugyldig OTP/bevis. |
| `401` | Manglende eller ugyldig autentisering; inkluderer `WWW-Authenticate: Bearer`. |
| `403` | Gyldig token uten nødvendig scope/rolle. |
| `404` | Ressursen finnes ikke eller er ikke synlig for klienten. |
| `409` | Duplikat eller konflikt med refererte data. |
| `429` | OTP-sendegrensen er nådd; `Retry-After` angir ventetid i sekunder. |
| `500` | Uventet serverfeil; bruk `requestId` ved feilsøking. |

Feilede operasjoner rulles tilbake. Feil OTP-forsøk telles likevel, slik at
forsøksgrensen håndheves på tvers av forespørsler.

## Lokal kjøring

Du trenger Java 21 og PostgreSQL med databasen `navstatus`.
`docker compose up -d postgres-db` starter en lokal database på port `3432`.
Bygg backend med `./mvnw clean install`, og start
`no.nav.statusplattform.server.StatusplattformServer` fra IDE-en.

Sett `DB_JDBC_URL=jdbc:postgresql://localhost:3432/navstatus?sslmode=disable`
for denne lokale databasen. Sett også `ENV=local`, `AZURE_APP_CLIENT_ID=local`
og `AZURE_APP_CLIENT_SECRET=local` som lokale plassholdere, ikke ekte innloggingsverdier.
Se [AppConfig.java](config/src/main/java/no/nav/statusplattform/AppConfig.java) for øvrige miljøvariabler.

Serveren bruker port `3005` som standard. API-dokumentasjonen finnes på
`http://localhost:3005/doc`. Databasemigreringer kjøres automatisk ved oppstart.
