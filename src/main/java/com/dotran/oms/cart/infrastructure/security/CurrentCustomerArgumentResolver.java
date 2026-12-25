package com.dotran.oms.cart.infrastructure.security;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.exception.UnauthenticatedException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * {@link CurrentCustomer}: oms-core's resolver gives the user of the token (and checks its audience); no user → 401, a
 * {@code sub} that is not a UUID → 403.
 */
@RequiredArgsConstructor
class CurrentCustomerArgumentResolver implements HandlerMethodArgumentResolver {

    private final HandlerMethodArgumentResolver currentUser;

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(CurrentCustomer.class)
                && CustomerId.class.equals(parameter.getParameterType());
    }

    @Override
    public CustomerId resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                      NativeWebRequest webRequest, WebDataBinderFactory binderFactory) throws Exception {
        if (!(currentUser.resolveArgument(parameter, mavContainer, webRequest, binderFactory) instanceof UserId user)) {
            throw new UnauthenticatedException();
        }
        return CustomerIds.parse(user.getValue()).orElseThrow(ForbiddenException::new);
    }
}
