package com.dotran.oms.cart.infrastructure.client;

import lombok.Getter;
import lombok.Setter;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

/** Where another service is. */
@Getter
@Setter
public class ServiceProperties {

    private String baseUrl;
    private Duration connectTimeout = Duration.ofMillis(500);

    /** @throws IllegalStateException when it is missing or not an http(s) address without a path; stops the start */
    URI address(String setting) {
        try {
            // An environment variable that is not set stays in the value as the text ${NAME}, which is no URI.
            URI uri = new URI(baseUrl == null ? "" : baseUrl);
            if (("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null
                    && (uri.getPath().isEmpty() || uri.getPath().equals("/"))) { // a path would be dropped by each call
                return uri;
            }
        } catch (URISyntaxException e) {
            // answered below
        }
        throw new IllegalStateException(setting + " is missing or not an http(s) address without a path");
    }
}
