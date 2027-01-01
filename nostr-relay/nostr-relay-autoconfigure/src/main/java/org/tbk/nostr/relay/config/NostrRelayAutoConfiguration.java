package org.tbk.nostr.relay.config;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.*;
import org.tbk.nostr.relay.handler.*;
import org.tbk.nostr.relay.interceptor.*;
import org.tbk.nostr.relay.request.NostrRequestReader;
import org.tbk.nostr.relay.support.EventToSubscribers;
import org.tbk.nostr.relay.support.SimpleEventStreamSupport;
import org.tbk.nostr.relay.support.SimpleNostrRelayPublisher;
import org.tbk.nostr.relay.support.SimpleSubscriptionSupport;
import org.tbk.nostr.relay.support.plugin.MessagePolicies;
import org.tbk.nostr.relay.validation.CreatedAtLimitEventValidator;
import org.tbk.nostr.relay.validation.DefaultEventValidator;
import org.tbk.nostr.relay.validation.EventValidator;

import java.util.List;

@AutoConfiguration
@ConditionalOnRelayEnabled
@EnableConfigurationProperties(NostrRelayProperties.class)
@RequiredArgsConstructor
public class NostrRelayAutoConfiguration {

    @NonNull
    private final NostrRelayProperties relayProperties;


    // relays searching stored events (NIP-50) should provide their own bean, interpreting queries like their storage
    @Bean
    @ConditionalOnMissingBean(SearchMatcher.class)
    SearchMatcher nostrRelaySimpleSearchMatcher() {
        return SearchMatcher.simple();
    }

    @Bean
    @ConditionalOnMissingBean(SubscriptionSupport.class)
    SimpleSubscriptionSupport nostrRelaySimpleSubscriptionSupport(SearchMatcher searchMatcher) {
        return new SimpleSubscriptionSupport(searchMatcher);
    }

    @Bean
    @ConditionalOnMissingBean(EventStreamSupport.class)
    // passes events on to subscribers in `postHandle`, which is invoked in reverse order: i.e. after the `postHandle`
    // methods of interceptors with a higher order value (e.g. NIP-09 and NIP-01 replaceable events, which might delete
    // the handled event)
    @Order(InterceptorOrder.EVENT_STREAM)
    SimpleEventStreamSupport nostrRelaySimpleEventStreamSupport() {
        return new SimpleEventStreamSupport();
    }

    // nobody asks for it
    @Bean
    @Lazy(false)
    @ConditionalOnMissingBean
    @ConditionalOnBean({SubscriptionSupport.class, EventStreamSupport.class})
    EventToSubscribers nostrRelayEventToSubscribers(SubscriptionSupport subscriptionSupport,
                                          EventStreamSupport eventStreamSupport) {
        return new EventToSubscribers(subscriptionSupport, eventStreamSupport);
    }

    @Bean
    @ConditionalOnBean({NostrSupport.class, EventToSubscribers.class})
    @ConditionalOnMissingBean(NostrRelayPublisher.class)
    NostrRelayPublisher simpleNostrRelayPublisher(ValidatingEventInterceptor validation, NostrSupport support,
                                                  EventToSubscribers subscribers, ObjectProvider<ClientOnlyEvents> clientOnly) {
        NostrRelayPublisher publisher = new SimpleNostrRelayPublisher(validation, support, subscribers);
        return event -> clientOnly.orderedStream()
                .filter(it -> it.events().test(event))
                .findFirst()
                .map(it -> OkResponse.newBuilder()
                        .setEventId(event.getId())
                        .setMessage("unsupported: Publishing %s takes a NostrRelayPublisher of the application.".formatted(it.what()))
                        .build())
                .orElseGet(() -> publisher.publish(event));
    }

    // validators
    @Bean
    @ConditionalOnMissingBean
    @Order(0)
    DefaultEventValidator nostrRelayDefaultEventValidator() {
        return new DefaultEventValidator();
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(10)
    CreatedAtLimitEventValidator nostrRelayCreatedAtLimitEventValidator() {
        return new CreatedAtLimitEventValidator(relayProperties.getCreatedAtLowerLimit(), relayProperties.getCreatedAtUpperLimit());
    }
    // validators - end

    // interceptors
    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.VALIDATION)
    ValidatingEventInterceptor nostrRelayValidatingEventRequestHandlerInterceptor(List<EventValidator> validators, MessageSource messageSource) {
        return new ValidatingEventInterceptor(validators, messageSource);
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.MAX_FILTER_COUNT)
    MaxFilterCountInterceptor nostrRelayMaxFilterCountReqRequestHandlerInterceptor() {
        return new MaxFilterCountInterceptor(relayProperties.getMaxFilterCount());
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.SUBSCRIPTION)
    @ConditionalOnBean(SubscriptionSupport.class)
    SubscriptionInterceptor nostrRelaySubscriptionHandlerInterceptor(SubscriptionSupport support) {
        return new SubscriptionInterceptor(support);
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.EVENT_RECEIVED)
    EventReceivedInterceptor nostrRelayEventReceivedInterceptor(ApplicationEventPublisher publisher) {
        return new EventReceivedInterceptor(publisher);
    }
    // interceptors - end

    // request handler
    @Bean
    @ConditionalOnBean(NostrSupport.class)
    @ConditionalOnMissingBean(ReqRequestHandler.class)
    DefaultReqRequestHandler nostrRelayDefaultReqRequestHandler(NostrSupport support) {
        return new DefaultReqRequestHandler(support);
    }

    @Bean
    @ConditionalOnBean(NostrSupport.class)
    @ConditionalOnMissingBean(EventRequestHandler.class)
    DefaultEventRequestHandler nostrRelayDefaultEventRequestHandler(NostrSupport support) {
        return new DefaultEventRequestHandler(support);
    }

    @Bean
    @Lazy(false)
    @ConditionalOnMissingBean(ReqRequestHandler.class)
    ReqRequestHandler nostrRelayMissingReqRequestHandler() {
        throw missingNostrSupport();
    }

    @Bean
    @Lazy(false)
    @ConditionalOnMissingBean(EventRequestHandler.class)
    EventRequestHandler nostrRelayMissingEventRequestHandler() {
        throw missingNostrSupport();
    }

    private static NostrRelaySetupException missingNostrSupport() {
        return new NostrRelaySetupException("It does not know where to keep events",
                "Add 'nostr-store-starter' and set 'org.tbk.nostr.store.url' (e.g. 'jdbc:sqlite:nostr.db'), define a bean of type NostrSupport, "
                + "or set 'org.tbk.nostr.relay.enabled' to false");
    }

    @Bean
    @ConditionalOnMissingBean(CloseRequestHandler.class)
    DefaultCloseRequestHandler nostrRelayDefaultCloseRequestHandler() {
        return new DefaultCloseRequestHandler();
    }


    @Bean
    @ConditionalOnMissingBean(AuthRequestHandler.class)
    DefaultAuthRequestHandler nostrRelayDefaultAuthRequestHandler() {
        return new DefaultAuthRequestHandler();
    }

    @Bean
    @ConditionalOnMissingBean(CountRequestHandler.class)
    DefaultCountRequestHandler nostrRelayDefaultCountRequestHandler() {
        return new DefaultCountRequestHandler();
    }

    @Bean
    @ConditionalOnMissingBean(UnknownRequestHandler.class)
    DefaultUnknownRequestHandler nostrRelayDefaultUnknownRequestHandler() {
        return new DefaultUnknownRequestHandler();
    }

    @Bean
    @ConditionalOnMissingBean(ParseErrorHandler.class)
    DefaultParseErrorHandler nostrRelayDefaultParseErrorHandler() {
        return new DefaultParseErrorHandler();
    }
    // request handler - end

    @Bean
    @ConditionalOnMissingBean(NostrWebSocketHandler.class)
    NostrRequestHandlerSupport nostrWebSocketHandler(ReqRequestHandler reqRequestHandler,
                                                     EventRequestHandler eventRequestHandler,
                                                     CloseRequestHandler closeRequestHandler,
                                                     CountRequestHandler countRequestHandler,
                                                     AuthRequestHandler authRequestHandler,
                                                     UnknownRequestHandler unknownRequestHandler,
                                                     ParseErrorHandler parseErrorHandler,
                                                     MessagePolicies messagePolicies) {
        return new NostrRequestHandlerSupport(
                reqRequestHandler,
                eventRequestHandler,
                closeRequestHandler,
                countRequestHandler,
                authRequestHandler,
                unknownRequestHandler,
                messagePolicies.guard(parseErrorHandler)
        );
    }

    @Bean
    @ConditionalOnMissingBean
    NostrRequestHandlerExecutionChain nostrRequestHandlerExecutionChain(List<RequestHandlerInterceptor> interceptors) {
        return new NostrRequestHandlerExecutionChain(interceptors);
    }

    @Bean
    @ConditionalOnMissingBean(NostrRequestReader.class)
    NostrRequestReader nostrRequestReader() {
        return new NostrRequestReader(relayProperties.getDefaultLimit(), relayProperties.getMaxLimitPerFilter());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(SessionKeepAlive.class)
    @Conditional(KeepAliveEnabledCondition.class)
    SessionKeepAlive nostrRelaySessionKeepAlive() {
        return new SessionKeepAlive(relayProperties.getPingInterval(), relayProperties.getIdleTimeout());
    }

    // not a candidate where the application injects its own `WebSocketHandler`
    @Bean(defaultCandidate = false)
    @ConditionalOnMissingBean
    NostrWebSocketHandlerDispatcher nostrWebSocketHandlerDispatcher(NostrRequestReader requestReader,
                                                                    NostrRequestHandlerExecutionChain executionChain,
                                                                    NostrWebSocketHandler nostrWebSocketHandler,
                                                                    List<ConnectionEstablishedHandler> connectionEstablishedHandler,
                                                                    List<ConnectionClosedHandler> connectionClosedHandler,
                                                                    List<RequestCompletedHandler> requestCompletedHandler,
                                                                    ObjectProvider<SessionKeepAlive> sessionKeepAlive) {
        return new NostrWebSocketHandlerDispatcher(
                requestReader,
                executionChain,
                nostrWebSocketHandler,
                connectionEstablishedHandler,
                connectionClosedHandler,
                requestCompletedHandler,
                relayProperties.getMaxMessageLength(),
                sessionKeepAlive.getIfAvailable()
        );
    }
}
