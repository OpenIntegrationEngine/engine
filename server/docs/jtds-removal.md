# jTDS is no longer included (4.8.0)

Open Integration Engine 4.8.0 no longer ships the jTDS 1.3.1 JDBC driver
(`net.sourceforge.jtds.jdbc.Driver`, `jdbc:jtds:` URLs). The Microsoft SQL
Server driver (`com.microsoft.sqlserver.jdbc.SQLServerDriver`, `jdbc:sqlserver:`
URLs) is now the only bundled SQL Server driver, and `database = sqlserver`
uses it by default.

jTDS had no release since 2013. It needed a patched copy of one of its classes
to complete TLS handshakes, and it does not implement JDBC 4 methods such as
`Connection.isValid()`. The Microsoft driver is maintained and supports current
TLS and SQL Server versions.

Tracking issue: https://github.com/OpenIntegrationEngine/engine/issues/597

## Before you upgrade: find what uses jTDS

There is no deprecation release, so check before upgrading. Run this against
your current server; it works the same whatever database OIE runs on.

1. Export the server configuration: Administrator, **Settings**, **Backup
   Config**, or from the CLI, `exportcfg "/path/to/backup.xml"`. The export
   includes every channel (disabled ones too), code templates, global scripts
   and the configuration map.

2. Look for jTDS references:

   ```sh
   grep -nE 'net\.sourceforge\.jtds|jdbc:jtds:' backup.xml
   ```

3. List the channels and code templates to fix:

   ```sh
   xmllint --xpath '//channel[contains(., "jtds")]/name/text()' backup.xml
   xmllint --xpath '//codeTemplate[contains(., "jtds")]/name/text()' backup.xml
   ```

4. Check what the export does not include:
   - `database.url` and `database.driver` (and `database-readonly.*`) in
     `conf/mirth.properties`, or the environment variables that set them in a
     container.
   - Script files loaded from disk at runtime, and anything in `custom-lib`.

## What happens on upgrade

- **OIE's own database.** If `mirth.properties` still selects jTDS (a
  `jdbc:jtds:` URL or `database.driver = net.sourceforge.jtds.jdbc.Driver`) and
  no jTDS jar is in `custom-lib`, the server stops at startup with a message
  saying what to change. For a URL without `;properties` it prints the
  equivalent Microsoft URL. It never prints property values, which can include
  a password.
- **First startup after the upgrade.** The server logs one warning listing every
  channel connector, channel script, code template, global script and
  configuration map entry that refers to jTDS. It does this once.
- **Database Reader/Writer and `DatabaseConnectionFactory`.** A channel still
  using jTDS fails to deploy or connect with an error pointing here.
  Channels are not rewritten automatically: jTDS and Microsoft URL properties
  don't map one to one, and a wrong guess about encryption or authentication
  could fail days later on a channel that rarely runs.
- **Driver list.** The stock "SQL Server/Sybase (jTDS)" entry is removed from the
  Database Reader/Writer driver list, unless a jTDS jar is on the server
  classpath. Entries you edited are kept. A channel using a driver that isn't
  in the list shows it as **Custom**.

## Switching to the Microsoft driver

### URL

| jTDS | Microsoft |
|---|---|
| `jdbc:jtds:sqlserver://host:1433/db` | `jdbc:sqlserver://host:1433;databaseName=db` |
| `;instance=NAME` | `;instanceName=NAME` (or `host\NAME`) |
| `;domain=CORP` (+ `user`, `password`), `;useNTLMv2=true` | `;integratedSecurity=true;authenticationScheme=NTLM;domain=CORP` (+ `user`, `password`) |
| `;ssl=off` (default) | `;encrypt=false`, only if you really need an unencrypted connection |
| `;ssl=request` / `;ssl=require` | `;encrypt=true` (default) |
| `;loginTimeout=N` (seconds) | `;loginTimeout=N` (seconds) |
| `;socketTimeout=N` (**seconds**) | `;socketTimeout=N` (**milliseconds**) |
| `;appName=X` | `;applicationName=X` |
| `;wsid=X` | `;workstationID=X` |
| `;sendStringParametersAsUnicode=false` | same |
| `;namedPipe=true` | not supported; use TCP |
| `;lastUpdateCount=true` | no equivalent; see below |
| `;useLOBs`, `;prepareSQL`, `;TDS`, `;charset` | no equivalent needed |

Driver class: `com.microsoft.sqlserver.jdbc.SQLServerDriver`. For OIE's own
database, `database = sqlserver` selects it, so `database.driver` can be left
unset.

### Encryption (the most common upgrade failure)

The Microsoft driver encrypts by default and validates the server's
certificate. jTDS did neither. If the server has a self-signed or internal-CA
certificate, either:

- add the CA to the Java trust store used by OIE (preferred), or
- add `;trustServerCertificate=true` to the URL. This encrypts, but doesn't
  verify the server's identity.

SQL Server 2022 and later also accept `;encrypt=strict` (TDS 8).

### Windows authentication

`authenticationScheme=NTLM` works from any OS with a user name and password,
like jTDS domain login did. `authenticationScheme=JavaKerberos` uses Kerberos.
`integratedSecurity=true` *without* a scheme uses the native
`mssql-jdbc_auth` DLL, which is Windows-only and not bundled.

### Behavior differences

These can change channel output or query results:

- **Date and time types.** jTDS returns `datetime2`, `date`, `time` and
  `datetimeoffset` columns as strings. The Microsoft driver returns typed values,
  so Database Reader XML formatting and `getString()` / `getTimestamp()`
  results in scripts can change.
- **Timestamp parameters.** The Microsoft driver sends `Timestamp` parameters as
  `datetime2`, while jTDS sent `datetime`. Against `DATETIME` columns,
  `WHERE ts = ?` can stop matching, and an inclusive upper bound ending in
  `.999` can miss rows. Adding `;datetimeParameterType=datetime` to the URL
  gives the same results as jTDS (tested on SQL Server 2022 and 2025; see #597).
- **LOBs.** With jTDS's default `useLOBs=true`, `(n)varchar(max)` came back as
  `Clob`. The Microsoft driver returns `String`. Database Reader handles both;
  scripts that call `getClob()` may need changes.
- **Update counts.** jTDS's `lastUpdateCount=true` hid row counts from
  triggers. With the Microsoft driver, use `SET NOCOUNT ON` in the trigger or
  batch, or read all update counts.
- **Driver classes.** Scripts that cast to `net.sourceforge.jtds.*` classes
  need rewriting.

## If you really need jTDS

Valid reasons include:

- **Sybase ASE** (`jdbc:jtds:sybase://`). The Microsoft driver can't connect to
  it. SAP's own driver, jConnect, is the recommended replacement.
- **SQL Server versions older than the Microsoft driver supports**
  (2000, 2005 and 2008-era).
- **Named pipes.** The Microsoft driver doesn't support them.

You can still supply the jar yourself. This is **unsupported**. Stock jTDS
1.3.1 doesn't have the TLS fix OIE's copy carried
([jTDS bug 725](https://sourceforge.net/p/jtds/bugs/725/)), so encrypted
connections to current SQL Server versions may fail.

1. Download `net.sourceforge.jtds:jtds:1.3.1` from Maven Central.
2. For **Database Reader/Writer channels and scripts**, add the jar as a
   library resource (**Settings**, **Resources**), and select that resource
   on the channel. The driver shows as **Custom** in the connector.
3. For **OIE's own database**, put the jar in `custom-lib` and set
   `database.driver = net.sourceforge.jtds.jdbc.Driver`. (`custom-lib` is on
   the server classpath unless `server.includecustomlib = false`.) The server
   logs a warning at each startup while it uses jTDS.
