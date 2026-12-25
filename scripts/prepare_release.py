"""Create this project's local release key once; never print passwords."""
import os
import secrets
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parent.parent
local = root / '.local'
local.mkdir(exist_ok=True)
key = local / 'release.jks'
properties = local / 'signing.properties'
if key.exists() != properties.exists():
    raise SystemExit('Incomplete signing setup: restore the matching local key/properties pair.')
if not key.exists():
    password = secrets.token_urlsafe(36)
    environment = dict(os.environ, YAMAIL_SIGNING_PASSWORD=password)
    keytool = Path(os.environ['JAVA_HOME']) / 'bin' / 'keytool.exe'
    subprocess.run([str(keytool), '-genkeypair', '-keystore', str(key), '-storetype', 'PKCS12',
                    '-alias', 'yamail', '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000',
                    '-storepass:env', 'YAMAIL_SIGNING_PASSWORD', '-keypass:env', 'YAMAIL_SIGNING_PASSWORD',
                    '-dname', 'CN=Yandex Mail Lite, O=Independent Android Client', '-noprompt'],
                   env=environment, check=True, capture_output=True)
    properties.write_text('storeFile=.local/release.jks\nkeyAlias=yamail\nstorePassword=' + password +
                          '\nkeyPassword=' + password + '\n', encoding='ascii')
print('Local release signing is ready. Keep .local/release.jks and .local/signing.properties together.')
