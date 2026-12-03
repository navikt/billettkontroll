# Billettkontroll

Applikasjon laget for å tilby SOAP-tjenesten erEgenAnsattEllerIFamilieMedEgenAnsatt til Infotrygd Facade. Denne
tjenesten ble tidligere tilbudt av bussen.

Kotlin-applikasjon som serverer en SOAP WebService med JDK HttpServer.

## Oversikt

- **SOAP Endpoint**: `/services/pipEgenAnsatt`
- **Health Check**: `/internal/health/liveness`

## Integrasjoner

Applikasjonen kaller [skjermede-personer-pip](https://github.com/navikt/skjermede-personer-pip) for å sjekke om en person er skjermet (egen ansatt).

| Miljø | URL |
|-------|-----|
| Dev | https://skjermede-personer-pip.intern.dev.nav.no |
| Prod | https://skjermede-personer-pip.intern.nav.no |

Autentisering skjer via Azure AD Client Credentials.

## Autentisering av SOAP-kall

Kun servicebrukeren i `ALLOWED_USERNAMES` tillates. Klienten må sende ett WS-Security UsernameToken
med brukernavn og et ikke-tomt passord med eksplisitt `PasswordText`-type. SAML, PasswordDigest
og tvetydige sikkerhetsheadere avvises. Passordet kontrolleres med direkte LDAP-bind over TLS;
applikasjonen lagrer ingen klientcredentials i miljøet og trenger ingen egen katalogbruker.

Følgende miljøvariabler må være satt før oppstart:

| Variabel | Innhold |
|----------|---------|
| `ALLOWED_USERNAMES` | Nøyaktig ett tillatt servicebrukernavn, ikke en kommaseparert liste |
| `LDAP_URL` | Én `ldaps://`-serveradresse, eventuelt med port, uten søkebase eller credentials |
| `LDAP_DOMAIN` | LDAP-domene som legges til det godkjente innkommende brukernavnet |

NAIS-manifestene setter følgende verdier og åpner utgående trafikk til aktuell LDAP-vert på port 636:

| Miljø | `LDAP_URL` | `LDAP_DOMAIN` |
|-------|------------|-----------------------|
| Dev / Q | `ldaps://ldapgw.preprod.local:636` | `preprod.local` |
| Prod | `ldaps://ldapgw.adeo.no:636` | `adeo.no` |

Brukernavnet kontrolleres mot `ALLOWED_USERNAMES` før LDAP-validering.
Bindprincipal bygges som `<innkommende brukernavn>@<LDAP_DOMAIN>`; klienten kan ikke velge domene.
Domenene er basert på historisk konfigurasjon. Bindformat, kontoens
tilstedeværelse i aktuelt domene, nettverkstilgang og CA-tillit må verifiseres før produksjonssetting.
JVM-ens standardoppsett for truststore beholdes. I kjøremiljøet må det verifiseres at
standardtruststoren bruker plattformens CA-bundle og inneholder nødvendige CA-er.
Ingen egen truststore eller `skipCaBundle: true` konfigureres; sertifikat- og vertsnavnkontroll beholdes.
Applikasjonen starter ikke uten påkrevd LDAP-konfigurasjon.
Tilkoblingstidsavbrudd er 3 sekunder og lesetidsavbrudd 5 sekunder.

Vellykket autentisering mellomlagres i 30 minutter per replika, regnet fra LDAP-forsøkets start.
Cachen inneholder bare en HMAC-fingerprint av brukernavn/passord med en tilfeldig prosesslokal nøkkel,
ikke passordet.
Cachetreff forlenger ikke levetiden. Et annet passord prøves mot LDAP og erstatter oppføringen
bare ved vellykket autentisering. Ved feil avvises forespørselen uten å fjerne en fortsatt gyldig
oppføring for det gamle passordet. Ved utløpt cache og LDAP-feil avvises også tidligere godkjente
credentials. Omstart tømmer cachen.

Rotasjon og sperring er ikke umiddelbar på tvers av replikaer: gamle credentials kan godtas frem
til lokal cache utløper. Begge passord kan dessuten være gyldige i LDAP under en rotasjon.
Feilpassord gir nye bindforsøk og kan utløse kontosperring i AD; kontopolicy og eventuell
begrensning av forsøk må avklares før produksjonssetting. Dagens trådhåndtering beholdes,
så et LDAP-kall kan forsinke andre forespørsler på samme replika.

## Lokal utvikling

### Forutsetninger

- Java 25
- Maven 3.9+

### Bygg og kjør

```bash
./mvnw clean package -DskipTests
java -jar target/billettkontroll-1.0.0-SNAPSHOT.jar
```

### Test endpoints

```bash
# Health
curl http://localhost:8080/internal/health/liveness

# WSDL
curl http://localhost:8080/services/pipEgenAnsatt?wsdl
```

### Docker

```bash
./mvnw clean package -DskipTests
docker build -t billettkontroll:latest .
docker run -p 8080:8080 billettkontroll:latest
```

## NAIS Deploy

Deployes automatisk via GitHub Actions ved push til `main`:

1. Maven bygger applikasjonen (med cache)
2. Docker image bygges og pushes
3. Deploy til dev-gcp
4. Deploy til prod-gcp

## Miljøer

| Miljø | URL |
|-------|-----|
| Dev | https://billettkontroll.intern.dev.nav.no |
| Prod | https://billettkontroll.intern.nav.no |

## Teknologi

- Kotlin 2.3
- JDK 25 HttpServer
- Metro JAX-WS (SOAP)
- Logback (logging)
- Jackson (JSON)
- Azure AD (autentisering)
