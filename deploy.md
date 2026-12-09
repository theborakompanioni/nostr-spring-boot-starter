
# Deployment

### Maven Central

All modules are deployed to Maven Central in one go with [JReleaser](https://jreleaser.org/) (see `deploy.gradle`):
every module publishes to a single staging repository in the root project (`build/staging-deploy`), which is then
deployed as a single deployment by `jreleaserDeploy`.

Publish all modules to Maven Central (notice params `signing.password`):
```sh
./gradlew --no-parallel \
    clean assemble -PjavadocEnabled \
    sign -Psigning.password=secret \
    publishNebulaPublicationToStagingDeployRepository \
    jreleaserDeploy -Prelease.version=1.0.0-SNAPSHOT
```

Publish an individual module to Maven Central (`clean` and `jreleaserDeploy` of the root project, so that only this
module is staged and deployed):
```sh
./gradlew --no-parallel \
    :clean :nostr:nostr-base:clean :nostr:nostr-base:assemble -PjavadocEnabled \
    :nostr:nostr-base:sign -Psigning.password=secret \
    :nostr:nostr-base:publishNebulaPublicationToStagingDeployRepository \
    :jreleaserDeploy -Prelease.version=1.0.0-SNAPSHOT
```

Add `--dryrun` to `jreleaserDeploy` to verify everything without uploading anything.

In your local `~/.jreleaser/config.properties` you need
```properties
JRELEASER_MAVENCENTRAL_USERNAME=<YOUR_USERNAME>
JRELEASER_MAVENCENTRAL_TOKEN=<YOUR_TOKEN>

JRELEASER_GITHUB_TOKEN=DO_NOT_SET_REAL_TOKEN___THIS_IS_JUST_TO_MAKE_THE_BUILD_HAPPY
```

## Resources
- Maven Central Publish Guide: https://central.sonatype.org/publish/publish-portal-api/
- https://discuss.gradle.org/t/how-to-publish-artifacts-signatures-asc-files-using-maven-publish-plugin/7422/24
- JReleaser (GitHub): https://github.com/jreleaser/jreleaser
- JReleaser (Docs): https://jreleaser.org/guide/latest/examples/maven/maven-central.html
