# EJBCA RA lab: setup guide

EJBCA Community + MariaDB ka local lab. **Sirf seekhne aur POC ke liye, production ke liye nahi.**
EJBCA 9.6.3 Community par test kiya gaya hai.

| Cheez | Address |
|---|---|
| Admin UI | `https://localhost:9443/ejbca/adminweb/` |
| RA Web | `https://localhost:9443/ejbca/ra/` |
| REST API | `https://localhost:9443/ejbca/ejbca-rest-api/v1/` |
| OCSP | `http://localhost:9080/ejbca/publicweb/status/ocsp` |

Ports 9080/9443 isliye hain ki is repo ke Spring Boot apps 8080 aur 8443 use karte hain.

**Chahiye:** Docker Compose, `bash` aur `openssl`. Windows par Git Bash ya WSL use karein.
Saari commands `ejbca/` folder se chalayein.

## Sabse aasaan tareeka: poora RA ek saath

**Chahiye:** Docker Desktop (chalu), Java 17 ya naya, aur Windows par Git Bash. Ports 389, 5432, 8080, 9080 aur 9443
khaali hone chahiye. `ejbca/` folder mein:

```bash
./start-local.sh
```

Ye EJBCA, PostgreSQL aur Samba AD chalata hai, aur CA, test users aur random passwords banata hai. Phir RA app
chalayein, ye window khuli rahne dein:

```bash
./run-ra.sh
```

Doosri window mein poora flow test karein (alice maangti hai, officer1 approve karta hai, certificate banta hai):

```bash
./test-ra.sh
```

Aakhir mein `SUCCESS` aana chahiye. AD users `alice`, `officer1`, `officer2`, `auditor1` ke passwords
`credentials/ad-<user>.password` mein hain.

EJBCA ki screens dekhne ke liye Step 2 karein; SuperAdmin ka password `credentials/superadmin.password` mein hai.
Apne haath se seekhna ho to neeche Step 1 se shuru karein (`start-local.sh` chala chuke hain to Step 1 aur 3 ho chuke hain).

## 1. EJBCA chalayein

```bash
cp .env.example .env
```

`.env` mein dono passwords badlein, phir:

```bash
docker compose up -d
```

```bash
docker compose logs -f ejbca
```

1-2 minute mein logs mein `Initial SuperAdmin client certificate enrollment URL` aur `Password` aayega.
Password note kar lein, phir `Ctrl+C` dabayein (EJBCA chalta rahega).

## 2. SuperAdmin certificate lein

1. Kholein: `https://localhost:9443/ejbca/ra/enrollwithusername.xhtml?username=superadmin`
   (logs mein port 443 likha hota hai, yahan **9443** hai). Certificate warning ko accept karein.
2. **Enrollment code** mein logs wala password daalein, **Check** dabayein.
3. **Key algorithm** mein `RSA 2048 bits` chunein. Default ek kamzor purana curve (B-163) hai, use na rakhein.
4. **Download PKCS#12** dabayein, aur file ko browser mein usi password se import karein.
5. Browser band karke dobara kholein, phir Admin UI kholein.

**Check:** page par `Welcome SuperAdmin` dikhe. Bina certificate ke `Authorization Denied` aana chahiye.

## 3. CA banayein

```bash
./setup-lab.sh cas
```

Isse `Corp Root CA` (RSA 4096, 10 saal), uske neeche `Corp Issuing CA` (RSA 3072, 5 saal) bante hain,
aur REST certificate API enable hoti hai.

OCSP nayi CA ko turant nahi pehchanta (`unauthorized` deta hai), isliye ek baar restart karein:

```bash
docker compose restart ejbca
```

**Check:** Admin UI → **CA Functions → Certificate Authorities** mein dono CA dikhein.

## 4. Profiles banayein (Admin UI)

Naam bilkul yahi rakhein, script inhe dhoondhti hai.

**a) Approval profile:** Supervision Functions → Approval Profiles
1. Naam `RA Officer Approval` → **Add** → **Edit**
2. Type `Accumulative Approval`, Number of Required Approvals `1`
3. **Allow Self Approved Request Editing** band rakhein → **Save**

**b) Certificate profile:** CA Functions → Certificate Profiles
1. `SERVER` ke aage **Clone** → naam `TLS-Server` → **Create from template** → **Edit**
2. Available Key Algorithms: `RSA`; Available Bit Lengths: `2048`, `3072`, `4096`
3. Validity: `200d`
4. Approval Settings → Add/Edit End Entity: `RA Officer Approval`
5. Available CAs: sirf `Corp Issuing CA` → **Save**

**c) End entity profile:** RA Functions → End Entity Profiles
1. **Add** → naam `TLS-Server-EE`
2. Subject DN Attributes mein `O, Organization` add karein (CN pehle se hai)
3. Subject Alternative Name mein `DNS Name` add karein
4. Default aur Available Certificate Profile: `TLS-Server`
5. Default aur Available CA: `Corp Issuing CA`
6. Available Tokens: `User Generated` aur `P12 file` → **Save**

## 5. RA roles aur users banayein

```bash
./setup-lab.sh roles
```

Lagbhag 2 minute lagte hain. Har user ka `.p12` aur password `credentials/` mein aata hai (git-ignored).

| User | Request | Approve | Revoke | Dekhna |
|---|---|---|---|---|
| `ra-operator` | Haan | Nahi | Nahi | Haan |
| `ra-officer` | Nahi | Haan | Haan | Haan |
| `ra-auditor` | Nahi | Nahi | Nahi | Haan, audit log bhi |

Roles ko sirf `TLS-Server-EE` profile ka access hai. **All profiles ka access na dein:** usme EJBCA ka
built-in `EMPTY` profile bhi aata hai, jisse bina approval ke certificate ban jata hai.

`RA Administrator` ke liye abhi SuperAdmin use karein. `End Entity` EJBCA role nahi hai, wo RA app se aayega.

## 6. Approval flow test karein

Windows par `.p12` import karne ke liye PowerShell mein (Chrome aur Edge ke liye; Firefox mein Settings →
Certificates → Import). `ra-officer` ki jagah doosra user bhi likh sakte hain:

```powershell
Import-PfxCertificate -FilePath .\credentials\ra-officer.p12 -CertStoreLocation Cert:\CurrentUser\My -Password (ConvertTo-SecureString (Get-Content .\credentials\ra-officer.password) -AsPlainText -Force)
```

Phir RA Web kholein: `https://localhost:9443/ejbca/ra/`. Browser poochhega ki kaunsa certificate use karna hai.
User badalne ke liye browser poora band karke dobara kholein.

CSR banayein (Git Bash mein `-subj` ki value `//CN=...` se shuru karein):

```bash
openssl req -new -newkey rsa:2048 -nodes -keyout app1.key -out app1.csr -subj "/CN=app1.corp.lab/O=Corp Lab" -addext "subjectAltName=DNS:app1.corp.lab"
```

1. **Operator:** RA Web → Make New Request → **Provided by user** → CSR paste karein → **Upload CSR** →
   username aur enrollment code bharein → **Confirm request**. **Request ID** note karein.
2. **Operator** ko Manage Requests menu nahi dikhega, yaani wo khud approve nahi kar sakta.
3. **Officer:** RA Web → Manage Requests → **Review** → **Approve**.
4. **Operator:** RA Web → Enroll → Use Request ID → ID → **Check** → enrollment code → **Download PEM**.
5. **Officer:** Search → certificate kholein → **Revoke**.

Revoke ke baad OCSP turant `revoked` batata hai. CRL agli baar banne par badalti hai; abhi banane ke liye:

```bash
docker exec ejbca /opt/keyfactor/bin/ejbca.sh ca createcrl "Corp Issuing CA"
```

## 7. Spring Boot RA ko jodna

Flow: **AD login → CSR → RA Officer approve → EJBCA → certificate.** Approval Spring Boot app mein hota hai,
EJBCA sirf certificate banata hai. Iske liye Step 1 aur 3 kaafi hain, Step 4-6 zaroori nahi.

```bash
./setup-lab.sh ra-app
```

Isse `RA-User-Auth` profiles (`profiles/` se), `RA Application` role, aur `credentials/` mein `ra-app.p12` aur
`management-ca.pem` bante hain. **`ra-app.p12` sambhal kar rakhein:** jiske paas ye hai wo EJBCA se seedha
certificate banwa sakta hai, bina approval ke.

`start-local.sh` ye sab khud karta hai. Apna AD ya database use karna ho to aage padhein.

App ko PostgreSQL aur Active Directory (ya Samba AD) chahiye. AD mein groups `PKI-RA-Officers`, `PKI-RA-Operators`,
`PKI-RA-Admins`, `PKI-Auditors` ke naam se hone chahiye. Repo ke main folder se, apni values ke saath:

```bash
export RA_DB_PASSWORD='...' AD_URL='ldap://localhost:389' AD_BASE_DN='DC=corp,DC=local' AD_SERVICE_USERNAME='svc-ra@corp.local' AD_SERVICE_PASSWORD='...'
```

```bash
export JWT_SECRET="$(openssl rand -hex 32)" EJBCA_CLIENT_KEYSTORE_PASSWORD="$(cat ejbca/credentials/ra-app.password)"
```

```bash
./mvnw spring-boot:run -Dspring-boot.run.main-class=com.company.ra.RAWebApplication
```

`JWT_SECRET` zaroor set karein. Default value git mein hai, usse koi bhi Officer ka token bana sakta hai.

| Kaam | Kaun | Call (`http://localhost:8080/api/v1`) |
|---|---|---|
| Login | Sab | `POST /auth/login` `{"username","password"}` |
| CSR dena | End Entity | `POST /certificates/requests` `{"csrPem","certificateType":"USER_AUTHENTICATION"}` |
| Pending list | Officer | `GET /certificates/requests?status=PENDING` |
| Approve | Officer | `POST /certificates/requests/{id}/approve` |
| Reject | Officer | `POST /certificates/requests/{id}/reject` `{"reason"}` |
| Dobara koshish (`ISSUE_FAILED`) | Officer | `POST /certificates/requests/{id}/retry` |
| Download | Maalik | `GET /certificates/requests/{id}/certificate` |
| Revoke | Officer | `POST /certificates/{serial}/revoke` `{"reason":"SUPERSEDED"}` |

Login ke alawa har call mein `Authorization: Bearer <token>` header lagta hai.

- CSR ka CN AD user ke `cn` se match karna chahiye. SAN ya doosre extensions wala CSR reject hota hai.
- Ek AD user ka EJBCA mein ek hi user banta hai, isliye wo dobara (renewal) certificate le sakta hai.
- Koi apni khud ki request approve ya reject nahi kar sakta.
- Abhi sirf `USER_AUTHENTICATION` chalta hai. Baaki types ke liye EJBCA profile banakar app mein jodna hoga.
- Officer ke bina turant certificate chahiye to `RA_AUTO_APPROVAL=true`.
- Password aur token app tak bina encryption ke jaate hain. Localhost ke bahar HTTPS aur `ldaps://` use karein.

## Band karna

Data rakhkar band karein:

```bash
docker compose --profile ra down
```

`docker compose --profile ra down -v` **sab kuch mita deta hai**, CA keys bhi. Uske baad `credentials/` folder bhi hatayein,
warna script purane certificates ko sahi maan legi.

## Dikkat aaye to

| Problem | Hal |
|---|---|
| `port is already allocated` | Us port par chal raha doosra program (jaise apna PostgreSQL) band karein |
| `copy .env.example to .env first` | Step 1 ki `cp` command chalayein |
| `EJBCA is still starting` | 1 minute rukkar script dobara chalayein |
| RA app: `ra-app.p12` nahi mili | Pehle `./setup-lab.sh ra-app`, app ko repo ke main folder se chalayein |
| RA app: status `ISSUE_FAILED` | EJBCA chal raha hai ya nahi dekhein, app ka log padhein, phir `/retry` |
| `end entity profile TLS-Server-EE not found` | Step 4 poora karein, naam check karein |
| `Authorization Denied` | Browser band karke kholein, sahi certificate chunein |
| Database password badalne par EJBCA na chale | Password pehli baar mein hi set hota hai; purana wapas rakhein |
