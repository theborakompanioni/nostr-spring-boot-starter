package org.tbk.nostr.relay.config;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.MessageSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.*;
import org.tbk.nostr.relay.handler.*;
import org.tbk.nostr.relay.interceptor.*;
import org.tbk.nostr.relay.request.NostrRequestReader;
import org.tbk.nostr.relay.support.EventToSubscribers;
import org.tbk.nostr.relay.support.SimpleEventStreamSupport;
import org.tbk.nostr.relay.support.SimpleSubscriptionSupport;
import org.tbk.nostr.relay.support.plugin.MessagePolicies;
import org.tbk.nostr.relay.validation.CreatedAtLimitEventValidator;
import org.tbk.nostr.relay.validation.DefaultEventValidator;
import org.tbk.nostr.relay.validation.EventValidator;

import java.util.List;

@ConditionalOnWebApplication
@AutoConfiguration
@EnableConfigurationProperties(NostrRelayProperties.class)
@RequiredArgsConstructor
public class NostrRelayAutoConfiguration {

    @NonNull
    private final NostrRelayProperties relayProperties;


    // relays searching stored events (NIP-50) should provide their own bean, interpreting queries like their storage
    @Bean
    @ConditionalOnMissingBean(SearchMatcher.class)
    SearchMatcher simpleSearchMatcher() {
        return SearchMatcher.simple();
    }

    @Bean
    @ConditionalOnMissingBean(SubscriptionSupport.class)
    SimpleSubscriptionSupport simpleSubscriptionSupport(SearchMatcher searchMatcher) {
        return new SimpleSubscriptionSupport(searchMatcher);
    }

    @Bean
    @ConditionalOnMissingBean(EventStreamSupport.class)
    // passes events on to subscribers in `postHandle`, which is invoked in reverse order: i.e. after the `postHandle`
    // methods of interceptors with a higher order value (e.g. NIP-09 and NIP-01 replaceable events, which might delete
    // the handled event)
    @Order(InterceptorOrder.EVENT_STREAM)
    SimpleEventStreamSupport simpleEventStreamSupport() {
        return new SimpleEventStreamSupport();
    }

    @Bean
    @ConditionalOnBean({SubscriptionSupport.class, EventStreamSupport.class})
    EventToSubscribers eventToSubscribers(SubscriptionSupport subscriptionSupport,
                                          EventStreamSupport eventStreamSupport) {
        return new EventToSubscribers(subscriptionSupport, eventStreamSupport);
    }

    // validators
    @Bean
    @Order(0)
    DefaultEventValidator defaultEventValidator() {
        return new DefaultEventValidator();
    }

    @Bean
    @Order(10)
    CreatedAtLimitEventValidator createdAtLimitEventValidator() {
        return new CreatedAtLimitEventValidator(relayProperties.getCreatedAtLowerLimit(), relayProperties.getCreatedAtUpperLimit());
    }
    // validators - end

    // interceptors
    @Bean
    @Order(InterceptorOrder.VALIDATION)
    ValidatingEventInterceptor validatingEventRequestHandlerInterceptor(List<EventValidator> validators, MessageSource messageSource) {
        return new ValidatingEventInterceptor(validators, messageSource);
    }

    @Bean
    @Order(InterceptorOrder.MAX_FILTER_COUNT)
    MaxFilterCountInterceptor maxFilterCountReqRequestHandlerInterceptor() {
        return new MaxFilterCountInterceptor(relayProperties.getMaxFilterCount());
    }

    @Bean
    @Order(InterceptorOrder.SUBSCRIPTION)
    @ConditionalOnBean(SubscriptionSupport.class)
    SubscriptionInterceptor subscriptionHandlerInterceptor(SubscriptionSupport support) {
        return new SubscriptionInterceptor(support);
    }
    // interceptors - end

    // request handler
    @Bean
    @ConditionalOnBean(NostrSupport.class)
    @ConditionalOnMissingBean(ReqRequestHandler.class)
    DefaultReqRequestHandler defaultReqRequestHandler(NostrSupport support) {
        return new DefaultReqRequestHandler(support);
    }

    @Bean
    @ConditionalOnBean(NostrSupport.class)
    @ConditionalOnMissingBean(EventRequestHandler.class)
    DefaultEventRequestHandler defaultEventRequestHandler(NostrSupport support) {
        return new DefaultEventRequestHandler(support);
    }

    @Bean
    @ConditionalOnMissingBean(CloseRequestHandler.class)
    DefaultCloseRequestHandler defaultCloseRequestHandler() {
        return new DefaultCloseRequestHandler();
    }


    @Bean
    @ConditionalOnMissingBean(AuthRequestHandler.class)
    DefaultAuthRequestHandler defaultAuthRequestHandler() {
        return new DefaultAuthRequestHandler();
    }

    @Bean
    @ConditionalOnMissingBean(CountRequestHandler.class)
    DefaultCountRequestHandler defaultCountRequestHandler() {
        return new DefaultCountRequestHandler();
    }

    @Bean
    @ConditionalOnMissingBean(UnknownRequestHandler.class)
    DefaultUnknownRequestHandler defaultUnknownRequestHandler() {
        return new DefaultUnknownRequestHandler();
    }

    @Bean
    @ConditionalOnMissingBean(ParseErrorHandler.class)
    DefaultParseErrorHandler defaultParseErrorHandler() {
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
    SessionKeepAlive sessionKeepAlive() {
        return new SessionKeepAlive(relayProperties.getPingInterval(), relayProperties.getIdleTimeout());
    }

    @Bean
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
