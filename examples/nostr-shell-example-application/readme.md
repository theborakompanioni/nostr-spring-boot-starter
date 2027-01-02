nostr-shell-example-application
===

A command line tool: generates keys, and "mines" notes with proof of work (NIP-13).

## Run

```shell
./gradlew -p examples/nostr-shell-example-application clean bootJar
java -jar examples/nostr-shell-example-application/build/libs/*-boot.jar
```

| Command                             | Generates                                                    |
|-------------------------------------|--------------------------------------------------------------|
| `identity`                          | a key pair                                                   |
| `identity-vanity --npub-prefix sat` | a key pair with a public key of your choice (`npub1sat...`)  |
| `persona --name alice`              | a key pair from a name: always the same, so for testing only |
| `pow --target 15 --json '{...}'`    | a note with proof of work, not signed                        |

`help` lists all commands, `help <command>` their options.

To run a single command, e.g. in a script:

```shell
java -Dspring.shell.interactive.enabled=false -jar examples/nostr-shell-example-application/build/libs/*-boot.jar \
  pow --target 15 --json '{"kind":1,"content":"GM"}'
```
