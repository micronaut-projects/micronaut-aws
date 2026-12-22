/*
 * Copyright 2017-2020 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.function.aws.proxy.security;

import com.amazonaws.serverless.proxy.model.ApiGatewayAuthorizerContext;
import com.amazonaws.serverless.proxy.model.AwsProxyRequestContext;
import com.amazonaws.serverless.proxy.model.CognitoAuthorizerClaims;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.function.aws.proxy.MicronautAwsProxyRequest;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.filters.AuthenticationFetcher;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * An authentication fetcher for {@link CognitoAuthorizerClaims}.
 *
 * <p>An API Gateway request is authenticated with the claims of its authorizer.
 * An Application Load Balancer request is authenticated with its {@code x-amzn-oidc-identity} header only if
 * {@value #TRUST_ALB_OIDC_IDENTITY_HEADER} is {@code true}: only a load balancer with an {@code authenticate-oidc}
 * action sets that header, otherwise the client's value is passed through. No other request is authenticated with
 * the header.</p>
 *
 * @author graemerocher
 * @since 1.1
 */
@Singleton
@Requires(classes = AuthenticationFetcher.class)
public class MicronautLambdaAuthenticationFetcher implements AuthenticationFetcher {

    public static final String HEADER_OIDC_IDENTITY = "x-amzn-oidc-identity";

    /**
     * Whether to authenticate an Application Load Balancer request with its {@code x-amzn-oidc-identity} header.
     * Enable it only if every load balancer that invokes the function has an {@code authenticate-oidc} action and
     * nothing else can invoke the function with an Application Load Balancer event. Default {@code false}.
     *
     * @since 3.18.1
     */
    public static final String TRUST_ALB_OIDC_IDENTITY_HEADER = "aws.lambda.alb.trust-oidc-identity-header";

    /**
     * @see <a href="https://tools.ietf.org/html/rfc7519#section-4.1">Registered Claims Names</a>
     */
    private static final List<String> REGISTERED_CLAIMS_NAMES = Arrays.asList("iss", "sub", "exp", "nbf", "iat", "jti", "aud");

    /**
     * @see <a href="https://openid.net/specs/openid-connect-core-1_0.html#StandardClaims">Standard Claims</a>
     */
    private static final List<String> ID_TOKEN_STANDARD_CLAIMS_NAMES = Arrays.asList(
            "name",
            "given_name",
            "family_name",
            "middle_name",
            "nickname",
            "preferred_username",
            "profile",
            "picture",
            "website",
            "email",
            "email_verified",
            "gender",
            "birthdate",
            "zoneinfo",
            "locale",
            "phone_number",
            "phone_number_verified",
            "address",
            "updated_at",
            "auth_time",
            "nonce",
            "acr",
            "amr",
            "azp");

    private final boolean trustAlbOidcIdentityHeader;

    /**
     * Creates a fetcher that never authenticates a request with its {@code x-amzn-oidc-identity} header.
     */
    public MicronautLambdaAuthenticationFetcher() {
        this(false);
    }

    /**
     * @param trustAlbOidcIdentityHeader Whether to authenticate an Application Load Balancer request with its
     *                                   {@code x-amzn-oidc-identity} header
     * @since 3.18.1
     */
    @Inject
    public MicronautLambdaAuthenticationFetcher(@Property(name = TRUST_ALB_OIDC_IDENTITY_HEADER, defaultValue = "false") boolean trustAlbOidcIdentityHeader) {
        this.trustAlbOidcIdentityHeader = trustAlbOidcIdentityHeader;
    }

    @Override
    public Publisher<Authentication> fetchAuthentication(HttpRequest<?> request) {
        if (request instanceof MicronautAwsProxyRequest) {
            MicronautAwsProxyRequest awsProxyRequest = (MicronautAwsProxyRequest) request;
            final AwsProxyRequestContext requestContext = awsProxyRequest
                    .getAwsProxyRequest()
                    .getRequestContext();
            final ApiGatewayAuthorizerContext authorizer = requestContext.getAuthorizer();

            if (authorizer != null) {
                final CognitoAuthorizerClaims claims = authorizer.getClaims();
                return Publishers.just(
                        Authentication.build(
                                authorizer.getPrincipalId(),
                                attributesOfClaims(claims)
                        )
                );
            } else if (trustAlbOidcIdentityHeader && requestContext.getElb() != null) {
                // only a load balancer with an authenticate-oidc action sets the header: API Gateway, and a load
                // balancer without that action, pass the client's value through
                final String v = request.getHeaders().get(HEADER_OIDC_IDENTITY);
                if (v != null) {
                    return Publishers.just(
                            Authentication.build(
                                    v,
                                    Collections.emptyMap()
                            )
                    );
                }
            }
        }
        return Publishers.empty();
    }

    /**
     * @see <a href="https://tools.ietf.org/html/rfc7519#section-4.1">Registered Claims Names</a>
     * @see <a href="https://openid.net/specs/openid-connect-core-1_0.html#StandardClaims">Standard Claims</a>
     * @param claims Cognito Claims
     * @return A map of claims
     */
    protected Map<String, Object> attributesOfClaims(CognitoAuthorizerClaims claims) {
        if (claims == null) {
            return Collections.emptyMap();
        }

        Map<String, Object> attributes = new HashMap<>();
        attributes.put("sub", claims.getSubject());
        attributes.put("aud", claims.getAudience());
        attributes.put("iss", claims.getIssuer());
        attributes.put("token_use", claims.getTokenUse());
        attributes.put("cognito:username", claims.getUsername());
        attributes.put("preferred_username", claims.getUsername());
        attributes.put("email", claims.getEmail());
        attributes.put("email_verified", claims.isEmailVerified());
        attributes.put("auth_time", claims.getAuthTime());
        attributes.put("iat", claims.getIssuedAt());
        attributes.put("exp", claims.getExpiration());

        for (String claim : Stream.concat(ID_TOKEN_STANDARD_CLAIMS_NAMES.stream(), REGISTERED_CLAIMS_NAMES.stream())
                .collect(Collectors.toList())) {
            String value = claims.getClaim(claim);
            if (value != null) {
                attributes.putIfAbsent(claim, value);
            }
        }

        return Collections.unmodifiableMap(attributes);
    }

}
