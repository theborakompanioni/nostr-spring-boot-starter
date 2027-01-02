# This justfile requires https://github.com/casey/just

# run "nostr-agentic" example application
[group("example")]
run-example-nostr-agentic profiles='development':
    @just --justfile examples/nostr-agentic-example-application/justfile run {{profiles}}

# run "nostr-shell" example application (from the jar: it is not interactive with gradle)
[group("example")]
run-example-nostr-shell profiles='development':
    @./gradlew -q -p examples/nostr-shell-example-application clean bootJar
    @SPRING_PROFILES_ACTIVE={{profiles}} \
      java -jar examples/nostr-shell-example-application/build/libs/*-boot.jar

# run "nostr-relay" example application
[group("example")]
run-example-nostr-relay port='7000' profiles='development':
    @SPRING_PROFILES_ACTIVE={{profiles}} \
      ./gradlew -p examples/nostr-relay-example-application \
        bootRun --args="--server.port={{port}}"
