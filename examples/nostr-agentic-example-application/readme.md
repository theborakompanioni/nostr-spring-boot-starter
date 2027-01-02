nostr-agentic-example-application
===

Asks a language model, and returns its answer as a signed Nostr event. The model runs on your machine, with
[Ollama](https://github.com/ollama/ollama) and [Spring AI](https://docs.spring.io/spring-ai/reference/index.html).

## Run

Needs Docker. The model is downloaded on the first start.

```shell
SPRING_PROFILES_ACTIVE=development ./gradlew -p examples/nostr-agentic-example-application bootRun
```

Add a profile to use another model, e.g. `development,gemma3`: see `application-*.yml` in
[resources](src/main/resources).

## Use

```shell
curl --silent http://localhost:8080/api/v1/nostr/event \
    --header 'Content-Type: application/json' \
    --data '{ "contents": "What day is today?" }'
```

The answer of the model is the `content` of the event:

```json
{
  "kind": 1,
  "content": "Today is a Monday. I'm not sure why, but it's Wednesday now too.",
  "pubkey": "f319269a...",
  "sig": "23994af7..."
}
```

All endpoints: http://localhost:8080/swagger-ui/
