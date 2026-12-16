#!/usr/bin/env bash
# Run only inside a disposable F-Droid buildserver container: --on-server removes sudo.
set -euo pipefail

exec > >(tee /output/build.log) 2>&1
source /etc/profile.d/bsenv.sh

export fdroidserver=/opt/geoweather-fdroidserver
# Reviewed upstream tooling; update deliberately rather than following master at build time.
FDROID_SERVER_REVISION=fc2c86473e66a44fc641f403c338a8b2cccfad88
git init "$fdroidserver"
git -C "$fdroidserver" remote add origin https://gitlab.com/fdroid/fdroidserver.git
git -C "$fdroidserver" fetch --depth 1 origin "$FDROID_SERVER_REVISION"
git -C "$fdroidserver" checkout --detach FETCH_HEAD
export PATH="$fdroidserver:$PATH"
export PYTHONPATH="$fdroidserver:$fdroidserver/examples"
export PYTHONUNBUFFERED=true
export ANDROID_HOME=/opt/android-sdk
export GRADLE_USER_HOME=/home/vagrant/.gradle

apt-get update
apt-get install -y --no-install-recommends openjdk-21-jdk-headless apksigcopier
# The comparison runs with system Python; verify its dependency before the expensive build.
/usr/bin/python3 -c 'import apksigcopier'
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
sdkmanager "platform-tools" "build-tools;35.0.0"

mkdir -p /work/metadata /work/build /work/logs /work/repo /work/tmp /work/unsigned
cd /work

# Test the checked-out commit (including PR merge commits), not the latest published release.
# Compare against /reference.apk after building; no published Binaries URL is needed.
python3 - << 'PY'
import json
from pathlib import Path
import re
import subprocess

source = Path('/checkout/app/build.gradle.kts').read_text()
version = re.search(r'versionName\s*=\s*"([^"]+)"', source).group(1)
code = int(re.search(r'versionCode\s*=\s*(\d+)', source).group(1))
commit = subprocess.check_output(
    ['git', '-c', 'safe.directory=/checkout', '-C', '/checkout', 'rev-parse', 'HEAD'],
    text=True,
).strip()
metadata = {
    'License': 'Apache-2.0',
    'RepoType': 'git',
    'Repo': '/checkout',
    'Builds': [{
        'versionName': version,
        'versionCode': code,
        'commit': commit,
        'subdir': 'app',
        'gradle': ['yes'],
    }],
}
Path('metadata/com.freetime.geoweather.yml').write_text(json.dumps(metadata, indent=2) + '\n')
PY

# Preserve diagnostics even if the source scanner or build rejects this commit.
collect_results() {
    for path in metadata logs repo/status tmp unsigned; do
        if [ -e "/work/$path" ]; then
            cp -r "/work/$path" /output/
        fi
    done
}
trap collect_results EXIT

chown -R vagrant:vagrant /work "$fdroidserver"
run_as_builder() {
    # sudo's secure_path overrides PATH even with --preserve-env.
    sudo --user vagrant env \
        HOME=/home/vagrant \
        PATH="$PATH" \
        PYTHONPATH="$PYTHONPATH" \
        PYTHONUNBUFFERED="$PYTHONUNBUFFERED" \
        JAVA_HOME="$JAVA_HOME" \
        ANDROID_HOME="$ANDROID_HOME" \
        ANDROID_SDK_ROOT="$ANDROID_HOME" \
        GRADLE_USER_HOME="$GRADLE_USER_HOME" \
        "$@"
}

# Check Maven Central from the same container/user before Gradle resolves plugins.
run_as_builder /usr/bin/python3 - << 'PY'
import tomllib
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen

with Path('/checkout/gradle/libs.versions.toml').open('rb') as catalog:
    version = tomllib.load(catalog)['versions']['kotlin']
for group, artifact in (
    ('org.jetbrains.kotlin.plugin.compose', 'org.jetbrains.kotlin.plugin.compose.gradle.plugin'),
    ('org.jetbrains.kotlin', 'compose-compiler-gradle-plugin'),
):
    url = f'https://repo.maven.apache.org/maven2/{group.replace(".", "/")}/{artifact}/{version}/{artifact}-{version}.pom'
    try:
        with urlopen(url, timeout=15) as response:
            print(f'Maven Central: HTTP {response.status} for {artifact}:{version}')
    except (URLError, OSError) as error:
        # Python and the Gradle JVM can have different proxy/TLS settings.
        print(f'Maven Central probe failed for {artifact}:{version}: {error}')
PY

# Local clones validate the source git directory separately from its working tree.
run_as_builder git config --global --add safe.directory /checkout
run_as_builder git config --global --add safe.directory /checkout/.git
run_as_builder /usr/bin/python3 "$fdroidserver/fdroid" \
    scanner --verbose --refresh --exit-code com.freetime.geoweather
run_as_builder /usr/bin/python3 "$fdroidserver/fdroid" \
    build --verbose --on-server --stop --test --refresh-scanner --scan-binary --no-tarball \
    com.freetime.geoweather

# Use the signature copier installed for system Python above.
# Keep the reconstructed APK in tmp so failed verification is included in the artifacts.
/usr/bin/python3 - << 'PY'
from pathlib import Path
import apksigcopier

apks = list(Path('tmp').glob('com.freetime.geoweather_*.apk'))
if len(apks) != 1:
    raise SystemExit(f'Expected one F-Droid test APK, found: {apks}')
import subprocess
import shutil

# Preserve the exact reference and compare both before and after signature copying.
shutil.copyfile('/reference.apk', '/output/reference.apk')
subprocess.run([
    '/usr/bin/python3', '/checkout/.github/scripts/compare-apks.py',
    '/reference.apk', str(apks[0]), '/output/unsigned-comparison.json',
], check=True)
apksigcopier.do_copy('/reference.apk', str(apks[0]), 'tmp/reproduced.apk')
subprocess.run([
    '/usr/bin/python3', '/checkout/.github/scripts/compare-apks.py',
    '/reference.apk', 'tmp/reproduced.apk', '/output/reproduced-comparison.json',
], check=True)
PY

APKSIGNER="$ANDROID_HOME/build-tools/35.0.0/apksigner"
"$APKSIGNER" verify --verbose --print-certs /reference.apk
"$APKSIGNER" verify --verbose --print-certs tmp/reproduced.apk
echo 'F-Droid signature reproduction passed.'
