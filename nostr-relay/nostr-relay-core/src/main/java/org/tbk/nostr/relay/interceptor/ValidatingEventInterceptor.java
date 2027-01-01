package org.tbk.nostr.relay.interceptor;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.validation.EventValidator;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Slf4j
@RequiredArgsConstructor
public class ValidatingEventInterceptor implements RequestHandlerInterceptor {

    // standardized machine-readable prefixes of NIP-01 and NIP-42 ("auth-required")
    private static final List<String> MACHINE_READABLE_PREFIXES = List.of(
            "duplicate:", "pow:", "blocked:", "rate-limited:", "invalid:", "restricted:", "mute:", "error:", "auth-required:"
    );

    @NonNull
    private final List<EventValidator> validators;

    @NonNull
    private final MessageSource messageSource;

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        return switch (request.getKindCase()) {
            case Request.KindCase.EVENT -> handleEventMessage(context, request, request.getEvent().getEvent());
            case Request.KindCase.AUTH -> handleEventMessage(context, request, request.getAuth().getEvent());
            default -> true;
        };
    }

    private boolean handleEventMessage(NostrRequestContext context, Request request, Event event) {
        return validate(event)
                .map(message -> Refusals.refuse(context, request, message))
                .orElse(true);
    }

    /**
     * @return why the event is refused, with a machine-readable prefix, or empty if it is valid
     */
    public Optional<String> validate(Event event) {
        BindException errors = new BindException(event, "event");
        for (EventValidator validator : validators) {
            ValidationUtils.invokeValidator(validator, event, errors);
            // skip remaining validators early in case of any error
            if (errors.hasErrors()) {
                break;
            }
        }
        if (!errors.hasErrors()) {
            return Optional.empty();
        }

        String message = errors.getAllErrors().stream().findFirst()
                .map(it -> messageSource.getMessage(it, Locale.getDefault()))
                .orElse("Invalid event.");

        log.debug("Validation of event {} failed: {}", event.getId(), message);

        return Optional.of(withOkResponseErrorMessagePrefixIfNecessary(message, "invalid"));
    }

    private String withOkResponseErrorMessagePrefixIfNecessary(String errorMessage, String defaultPrefix) {
        return hasOkResponseErrorMessagePrefix(errorMessage) ? errorMessage : String.format("%s: %s", defaultPrefix, errorMessage);
    }

    private boolean hasOkResponseErrorMessagePrefix(String errorMessage) {
        return MACHINE_READABLE_PREFIXES.stream().anyMatch(errorMessage::startsWith);
    }
}
