package com.inventrypro.security;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;

/** Refuses to run an application that contains an endpoint nobody decided the access rules for. */
@Component
@RequiredArgsConstructor
public class AccessAnnotationsValidator {
    @Qualifier("requestMappingHandlerMapping")
    private final RequestMappingHandlerMapping mappings;

    @EventListener(ApplicationReadyEvent.class)
    void validate() {
        List<String> open = unprotected();
        if (!open.isEmpty()) throw new IllegalStateException("Endpoints without an access annotation: " + open);
    }

    public List<String> unprotected() {
        return mappings.getHandlerMethods().values().stream()
                .filter(h -> h.getBeanType().getName().startsWith("com.inventrypro"))
                .filter(h -> AccessInterceptor.ACCESS.stream().allMatch(a -> AccessInterceptor.find(h, a) == null))
                .map(HandlerMethod::getShortLogMessage)
                .toList();
    }
}
