package com.paygate.api.internal;

import com.paygate.shared.DomainException;
import com.paygate.shared.ErrorCode;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** Fills a Shop parameter from "Authorization: Bearer &lt;secret key&gt;", or answers 401. */
class ApiKeyAuthenticator implements HandlerMethodArgumentResolver {

    private static final String BEARER = "Bearer ";

    private final MerchantDirectory merchants;

    ApiKeyAuthenticator(MerchantDirectory merchants) {
        this.merchants = merchants;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == Shop.class;
    }

    @Override
    public Shop resolveArgument(MethodParameter parameter, ModelAndViewContainer view,
                                NativeWebRequest request, WebDataBinderFactory binder) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER)) {
            var shop = merchants.bySecretKey(header.substring(BEARER.length()));
            if (shop.isPresent()) {
                return shop.get();
            }
        }
        // the same answer for a missing and a wrong key: say nothing about which keys exist
        throw new DomainException(ErrorCode.UNAUTHORIZED, "A valid secret key is required");
    }
}
