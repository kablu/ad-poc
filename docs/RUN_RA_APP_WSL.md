# Run the RA web application in WSL

Do [EJBCA_SETUP.md](EJBCA_SETUP.md) first. Run everything from the repository root.
This is a local test setup with sample passwords.

## 1. Tools

```bash
sudo apt update && sudo apt install -y openjdk-21-jdk jq curl unzip openssl
```

## 2. PostgreSQL

```bash
docker run -d --name ra-postgres --restart unless-stopped -p 127.0.0.1:5432:5432 -e POSTGRES_DB=ra_db -e POSTGRES_USER=ra_user -e POSTGRES_PASSWORD=change_this_password -v ra-postgres-data:/var/lib/postgresql/data postgres:16
```

## 3. Active Directory (Samba)

```bash
docker compose -f docker-compose-samba-ad.yml up -d samba-ad
```

Wait until this prints the domain `sambaad.local`:

```bash
docker exec samba-ad-dc samba-tool domain info 127.0.0.1
```

Create a user (`jdoe`) and an RA officer (`alice`):

```bash
docker exec samba-ad-dc bash -c "
samba-tool user create jdoe 'Password@123' --given-name=John --surname=Doe --mail-address=john.doe@sambaad.local
samba-tool user create alice 'Password@123' --given-name=Alice --surname=Smith --mail-address=alice@sambaad.local
samba-tool group add PKI-RA-Users
samba-tool group add PKI-RA-Officers
samba-tool group addmembers PKI-RA-Users jdoe
samba-tool group addmembers PKI-RA-Officers alice"
```

`PKI-RA-Admins`, `PKI-RA-Officers`, `PKI-RA-Operators` and `PKI-Auditors` map to RA roles. A
user needs at least one group of any name to request certificates.

## 4. Settings

```bash
cat > ra-app.env <<'EOF'
AD_URL=ldap://localhost:389
AD_BASEDN=DC=sambaad,DC=local
AD_SERVICEACCOUNT_USERNAME=Administrator@sambaad.local
AD_SERVICEACCOUNT_PASSWORD=CompanyAdmin@123
MANAGEMENT_HEALTH_LDAP_ENABLED=false
EOF
```

## 5. Start the application

```bash
set -a; . ./ra-app.env; set +a
./mvnw spring-boot:run -Dspring-boot.run.main-class=com.company.ra.RAWebApplication -Dmaven.test.skip=true
```

It is ready at `Started RAWebApplication`. Keep this terminal open. The application is a REST
API without web pages.

## 6. Try it (second terminal, repository root)

```bash
curl -s http://localhost:8080/actuator/health
```

Log in as both users:

```bash
API=http://localhost:8080/api/v1
login() { local id; id=$(curl -s $API/auth/challenge -H 'Content-Type: application/json' -d "{\"username\":\"$1\"}" | jq -r .challengeId); curl -s $API/auth/login -H 'Content-Type: application/json' -d "{\"username\":\"$1\",\"challengeId\":\"$id\",\"encryptedResponse\":\"x\"}" | jq -r .token; }
JDOE=$(login jdoe); ALICE=$(login alice)
```

jdoe requests a document signing certificate:

```bash
openssl req -new -newkey rsa:2048 -nodes -keyout /tmp/jdoe.key -out /tmp/jdoe.csr -subj "/CN=John Doe"
REQ=$(jq -n --rawfile csr /tmp/jdoe.csr '{csrPem:$csr, certificateType:"DOCUMENT_SIGNING"}' | curl -s $API/certificates/requests -H "Authorization: Bearer $JDOE" -H 'Content-Type: application/json' -d @- | jq -r .requestId); echo $REQ
```

alice approves it, and jdoe downloads the certificate:

```bash
curl -s -X POST $API/certificates/requests/$REQ/approve -H "Authorization: Bearer $ALICE" | jq
curl -s $API/certificates/requests/$REQ/certificate -H "Authorization: Bearer $JDOE" | jq -r .certificatePem | openssl x509 -noout -subject -issuer -dates
```

## Known problem: login does not check the password

`ActiveDirectoryService.authenticate` only checks that the user exists in AD, which is why the
login above works with `"x"`. Anyone who can reach the application and knows an officer's
username can approve requests. Do not expose the application to a network until this is fixed.
