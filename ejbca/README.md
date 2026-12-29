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

Har user ke liye alag browser profile banayein aur usme sirf uski `.p12` import karein.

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

## Agla phase: Spring Boot RA ko jodna

Community edition mein ye REST calls test ki gayi hain, client certificate (mTLS) ke saath:

| Kaam | Call |
|---|---|
| Certificate banana | `POST /certificate/pkcs10enroll` |
| Revoke karna | `PUT /certificate/{issuer_dn}/{serial}/revoke?reason=SUPERSEDED` |

**Zaroori:** `pkcs10enroll` us certificate profile par **400 error** deta hai jisme approval laga ho.
Isliye RA app ke liye alag certificate profile (bina approval), alag end entity profile aur alag role banayein,
aur approval Spring Boot app mein rakhein (`ra-functional-req.md`, FR-4). Us client certificate ki key
bahut sambhal kar rakhein, kyunki uspar EJBCA ki taraf se approval nahi hoga.

## Band karna

Data rakhkar band karein:

```bash
docker compose down
```

`docker compose down -v` **sab kuch mita deta hai**, CA keys bhi.

## Dikkat aaye to

| Problem | Hal |
|---|---|
| `copy .env.example to .env first` | Step 1 ki `cp` command chalayein |
| `EJBCA is still starting` | 1 minute rukkar script dobara chalayein |
| `end entity profile TLS-Server-EE not found` | Step 4 poora karein, naam check karein |
| `Authorization Denied` | Browser band karke kholein, sahi certificate chunein |
| Database password badalne par EJBCA na chale | Password pehli baar mein hi set hota hai; purana wapas rakhein |
