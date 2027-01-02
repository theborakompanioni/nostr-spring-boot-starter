# Contributing to nostr-spring-boot-starter

Thanks for taking the time to contribute!

- **Bugs and ideas:** search the [issues](https://github.com/theborakompanioni/nostr-spring-boot-starter/issues) first, then
  create one. For a bug, tell how to reproduce it, ideally with a small example and the latest `devel` branch.
- **Pull requests:** please ask in an issue before you start anything significant. Create a branch off `devel`, keep the
  change focused, add tests, and run `./gradlew check`. Open the pull request against `devel`, and describe the
  change in the imperative, present tense: "change", not "changed" or "changes".

## Development

### Requirements
- java >=25
- docker

### Build
```shell script
./gradlew build -x test
```

### Test
```shell script
./gradlew test integrationTest --no-parallel
```

Run the full test suite (including load tests):
```shell script
CI=true ./gradlew test integrationTest e2eTest --no-parallel
```

### NIP Compliance
The relay is verified against the revision of the NIPs in [`.github/nips.env`](.github/nips.env). The compliance tests, e.g.
[`NostrRelayComplianceTest`](examples/nostr-relay-example-application/src/integTest/java/org/tbk/nostr/example/relay/NostrRelayComplianceTest.java),
cite the requirements they verify.

A [weekly workflow](.github/workflows/nips.yml) fails if one of these NIPs has changed since (run it locally with
`.github/scripts/check-nips.sh`). Then review the changes, adapt the relay and its tests, and update the revision, also in
the links of the tests.

## License

By contributing your code, you agree to license your contribution under the [Apache License](LICENSE).
