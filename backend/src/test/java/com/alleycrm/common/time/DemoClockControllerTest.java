package com.alleycrm.common.time;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alleycrm.account.GuestPrincipal;
import com.alleycrm.common.TestCsrf;
import com.alleycrm.TestcontainersConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest(properties = "app.demo-tools.enabled=true")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@WithMockUser
class DemoClockControllerTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    AppClock appClock;

    @Autowired
    Clock clock;

    @AfterEach
    void reset() {
        appClock.reset();
    }

    @Test
    void Clock_빈과_AppClock은_같은_시계() {
        org.assertj.core.api.Assertions.assertThat(clock).isSameAs(appClock);
    }

    @Test
    void 분_단위로_앞당긴다() throws Exception {
        mvc.perform(post("/api/v1/demo/clock").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"advanceMinutes\": 1440}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offsetSeconds").value(86400));
    }

    @Test
    void 특정_시각으로_맞춘다() throws Exception {
        mvc.perform(post("/api/v1/demo/clock").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"at\": \"2026-12-01T00:00:00Z\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.now").value(org.hamcrest.Matchers.startsWith("2026-12-01T00:00")));
    }

    @Test
    void 둘_다_보내거나_둘_다_없으면_invalid() throws Exception {
        mvc.perform(post("/api/v1/demo/clock").with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid"));
    }

    @Test
    void 되돌리면_offset_0() throws Exception {
        appClock.advance(Duration.ofHours(3));

        mvc.perform(delete("/api/v1/demo/clock").with(TestCsrf.csrf(mvc)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offsetSeconds").value(0));
        mvc.perform(get("/api/v1/demo/clock"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offsetSeconds").value(0));
    }

    @Test
    void 비회원은_시계를_읽을_수_있지만_변경하거나_초기화할_수_없다() throws Exception {
        appClock.advance(Duration.ofHours(3));

        mvc.perform(get("/api/v1/demo/clock").with(guest()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.now").isString())
                .andExpect(jsonPath("$.offsetSeconds").value(10800))
                .andExpect(jsonPath("$.jobs").isEmpty());

        mvc.perform(post("/api/v1/demo/clock").with(guest()).with(TestCsrf.csrf(mvc))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"advanceMinutes\": 60}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        mvc.perform(delete("/api/v1/demo/clock").with(guest()).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        mvc.perform(get("/api/v1/demo/clock").with(guest()))
                .andExpect(jsonPath("$.offsetSeconds").value(10800));

        mvc.perform(get("/api/v1/auth/me").with(guest()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden_role"));
        mvc.perform(get("/api/v1/guest/reservations").with(guest()))
                .andExpect(status().isOk());
    }

    @Test
    void 미인증_조회와_변경은_기존_인증과_CSRF_규칙을_따른다() throws Exception {
        mvc.perform(get("/api/v1/demo/clock").with(anonymous()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));

        mvc.perform(post("/api/v1/demo/clock").with(anonymous()).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
        mvc.perform(delete("/api/v1/demo/clock").with(anonymous()).with(TestCsrf.csrf(mvc)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));

        mvc.perform(post("/api/v1/demo/clock").with(anonymous()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
        mvc.perform(delete("/api/v1/demo/clock").with(anonymous()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("csrf_invalid"));
    }

    static RequestPostProcessor guest() {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                new GuestPrincipal("01000001234"), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + GuestPrincipal.ROLE))));
    }
}
