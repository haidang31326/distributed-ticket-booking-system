package com.example.apigateway.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @Test
    void generatesCorrelationIdForDownstreamRequestResponseAndMdc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcDuringFilter = new AtomicReference<>();
        AtomicReference<String> forwardedHeader = new AtomicReference<>();
        AtomicReference<Boolean> headerNameIncluded = new AtomicReference<>(false);

        FilterChain chain = (req, res) -> {
            HttpServletRequest httpReq = (HttpServletRequest) req;
            mdcDuringFilter.set(MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY));
            forwardedHeader.set(httpReq.getHeader(CorrelationIdFilter.CORRELATION_ID_HEADER));
            headerNameIncluded.set(Collections.list(httpReq.getHeaderNames()).stream()
                    .anyMatch(CorrelationIdFilter.CORRELATION_ID_HEADER::equalsIgnoreCase));
        };

        filter.doFilter(request, response, chain);

        String responseHeader = response.getHeader(CorrelationIdFilter.CORRELATION_ID_HEADER);
        assertThat(responseHeader).isNotBlank();
        assertThat(forwardedHeader.get()).isEqualTo(responseHeader);
        assertThat(mdcDuringFilter.get()).isEqualTo(responseHeader);
        assertThat(headerNameIncluded.get()).isTrue();
        assertThat(MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY)).isNull();
    }

    @Test
    void preservesIncomingCorrelationIdAndClearsMdcOnException() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationIdFilter.CORRELATION_ID_HEADER, "trace-abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain failingChain = (req, res) -> {
            assertThat(MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY)).isEqualTo("trace-abc-123");
            throw new ServletException("downstream boom");
        };

        assertThatThrownBy(() -> filter.doFilter(request, response, failingChain))
                .isInstanceOf(ServletException.class);

        assertThat(response.getHeader(CorrelationIdFilter.CORRELATION_ID_HEADER)).isEqualTo("trace-abc-123");
        assertThat(MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY)).isNull();
    }
}
