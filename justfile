# This justfile requires https://github.com/casey/just

# run example applications
import 'examples.just'

# Load environment variables from `.env` file.
set dotenv-load
# Fail the script if the env file is not found.
set dotenv-required

project_dir := justfile_directory()

# print available targets
[group("project-agnostic")]
default:
    @just --list --justfile {{justfile()}}

# evaluate and print all just variables
[group("project-agnostic")]
evaluate:
    @just --evaluate

# print system information such as OS and architecture
[group("project-agnostic")]
system-info:
    @echo "architecture: {{arch()}}"
    @echo "os: {{os()}}"
    @echo "os family: {{os_family()}}"

# clean (remove) the build artifacts
[group("development")]
clean:
    @./gradlew clean

# compile the project
[group("development")]
build:
    @./gradlew build -x test

# list dependency tree of this project
[group("development")]
dependencies:
    @./gradlew dependencyTree

# run unit tests
[group("development")]
test *args='':
    @./gradlew test {{args}}

# run integration tests
[group("development")]
test-integration *args='':
    @./gradlew integrationTest --no-parallel {{args}}

# run integration tests  (with `--rerun-tasks`)
[group("development")]
test-integration-force *args='':
    @just test-e2e --rerun-tasks {{args}}

# run end-to-end tests
[group("development")]
test-e2e *args='':
    @./gradlew e2eTest --no-parallel

# run end-to-end tests (with `--rerun-tasks`)
[group("development")]
test-e2e-force *args='':
    @just test-e2e --rerun-tasks {{args}}

# run all tests
[group("development")]
test-all *args='':
    @./gradlew test integrationTest e2eTest --no-parallel {{args}}

# run all tests (with `--rerun-tasks`)
[group("development")]
test-all-force *args='':
    @just test-all --rerun-tasks {{args}}

# build javadocs
[group("development")]
javadoc *args='':
    @./gradlew javadoc -PjavadocEnabled {{args}}

# update metadata for dependency verification
[group("development")]
update-verification *args='':
   @./gradlew \
     -Dorg.gradle.caching=false \
     -Dorg.gradle.configureondemand=false \
     -Dorg.gradle.parallel=false \
     dependencies dependencyTree \
     --write-verification-metadata pgp,sha256 --export-keys --write-locks \
     {{args}}

# update dependency lockfiles
[group("development")]
update-lockfiles *args='':
    @./gradlew \
     -Dorg.gradle.caching=false \
     -Dorg.gradle.configureondemand=false \
     -Dorg.gradle.parallel=false \
     dependencies dependencyTree \
     --write-locks \
     {{args}}

# check style
[group("development")]
checkstyle *args='':
    @./gradlew checkstyleMain checkstyleTest checkstyleTestFixtures checkstyleIntegTest checkstyleE2eTest {{args}}

# spot bugs (add `-PspotbugsAllSourceSets` to include tests)
[group("development")]
spotbugs *args='':
    @./gradlew spotbugsMain spotbugsTest spotbugsIntegTest spotbugsE2eTest {{args}}

# lint files
[group("development")]
lint *args='':
    @./gradlew autoLintGradle --no-parallel {{args}}

# deploy a snapshot to maven central from this machine (see deploy.md), e.g. `just deploy-snapshot 0.7.0-SNAPSHOT`
[group("release")]
deploy-snapshot version: (_require-snapshot-version version)
    @./gradlew --no-parallel -Prelease.version={{version}} -PjavadocEnabled clean assemble publishNebulaPublicationToStagingDeployRepository jreleaserDeploy

# deploy a snapshot of a pushed branch (default: current branch) via github actions (see deploy.md), e.g. `just deploy-snapshot-github 0.7.0-SNAPSHOT`
[group("release")]
deploy-snapshot-github version branch='': (_require-snapshot-version version)
    #!/usr/bin/env bash
    set -euo pipefail
    branch="{{branch}}"
    branch="${branch:-$(git rev-parse --abbrev-ref HEAD)}"
    if [ "$branch" = "HEAD" ]; then
        echo "error: detached HEAD - pass the branch explicitly, e.g. 'just deploy-snapshot-github {{version}} devel'" >&2
        exit 1
    fi
    echo "Deploying '{{version}}' from branch '$branch' (as pushed to github) - approve the deployment in the workflow run."
    gh workflow run deploy.yml --ref "$branch" -f version="{{version}}"

# verify a deployment without uploading anything, e.g. `just deploy-dry-run 0.7.0 -Psigning.password="$SIGNING_PASSWORD"`
# (artifacts are only signed if signing is configured, see publish.gradle)
[group("release")]
[positional-arguments]
deploy-dry-run version *args:
    #!/usr/bin/env bash
    set -euo pipefail
    shift # the remaining arguments are passed to gradle as given (quoting preserved)
    ./gradlew --no-parallel -Prelease.version="{{version}}" -PjavadocEnabled "$@" clean assemble sign publishNebulaPublicationToStagingDeployRepository jreleaserDeploy --dryrun

# install all modules into the local maven repository (~/.m2), e.g. `just install 0.7.0-SNAPSHOT`
[group("release")]
install version: (_require-snapshot-version version)
    @./gradlew --no-configuration-cache -Prelease.version={{version}} -PjavadocEnabled publishNebulaPublicationToMavenLocal

# same versions as accepted by the deploy workflow (.github/workflows/deploy.yml)
_require-snapshot-version version:
    #!/usr/bin/env bash
    [[ "{{version}}" =~ ^[0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT$ ]] || { echo "error: not a snapshot version: '{{version}}' (expected e.g. '0.7.0-SNAPSHOT')" >&2; exit 1; }
