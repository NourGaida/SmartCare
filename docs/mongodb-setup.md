# MongoDB development setup

The backend uses the official MongoDB Java synchronous driver. MongoDB is
required for database operations and `/smartcare/api/health/database`; the
existing `/smartcare/api/health` endpoint does not require MongoDB.

## Initial collections

The initial collection names are defined in
`com.smartcare.database.SmartCareCollections`:

- `users`
- `devices`
- `measurements`
- `scores`
- `alerts`
- `audit`
- `configuration`

MongoDB creates a collection when the first document is inserted unless it is
created explicitly. This prototype keeps collection creation lazy: it avoids
creating empty collections before the corresponding feature writes data, and
lets the application deploy and its basic health endpoint run while MongoDB is
unavailable. The database health endpoint verifies connectivity but does not
create collections.

## Run MongoDB locally on Windows

Use either a MongoDB Community Server installed as a Windows service:

```powershell
Get-Service MongoDB
Start-Service MongoDB
```

Or, if Docker Desktop is installed and running:

```powershell
docker run --name smartcare-mongodb -p 27017:27017 -d mongo:8.0
```

The default connection assumes MongoDB listens locally on port `27017`.

## Configuration

The backend reads these environment variables when its MongoDB service starts:

| Variable | Default | Purpose |
| --- | --- | --- |
| `MONGODB_URI` | `mongodb://localhost:27017` | MongoDB connection URI |
| `MONGODB_DATABASE` | `smartcare` | Database name |

Set them in the PowerShell window that starts WildFly:

```powershell
$env:MONGODB_URI = "mongodb://localhost:27017"
$env:MONGODB_DATABASE = "smartcare"
```

Do not put production credentials in source control or expose the connection
URI in logs.

## Build and deploy

From the project root, build the WAR:

```powershell
mvn clean package
```

Set `JAVA_HOME` to a Java 25 JDK and start WildFly 42 in a PowerShell window.
Replace the example path with the WildFly installation directory:

```powershell
$WildFlyHome = "C:\wildfly-42"
$env:MONGODB_URI = "mongodb://localhost:27017"
$env:MONGODB_DATABASE = "smartcare"
& "$WildFlyHome\bin\standalone.bat"
```

In another PowerShell window, deploy the WAR using WildFly's deployments
directory:

```powershell
$WildFlyHome = "C:\wildfly-42"
Copy-Item ".\target\smartcare.war" "$WildFlyHome\standalone\deployments\smartcare.war" -Force
```

Check the WildFly console for a successful deployment message.

## Test the endpoints

```powershell
curl.exe -i http://localhost:8080/smartcare/api/health
curl.exe -i http://localhost:8080/smartcare/api/health/database
```

The basic health endpoint should return HTTP 200 and `{"status":"ok"}`. With
MongoDB running, the database endpoint should return HTTP 200 with a response
similar to `{"status":"ok","database":"smartcare"}`. If MongoDB cannot be
reached, it should return HTTP 503 with `status` set to `unavailable` and a
generic message; it does not return credentials or driver exception details.
