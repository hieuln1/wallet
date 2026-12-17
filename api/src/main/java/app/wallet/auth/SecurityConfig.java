// nexxo-fp: 49ae76b4
package app.wallet.auth;

import app.wallet.common.ErrorCode;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

@Configuration
class SecurityConfig {
    @Bean
    SecurityFilterChain filterChain(
            HttpSecurity http,
            Sessions sessions,
            JsonMapper json,
            @Value("${wallet.origin}") String origin,
            @Value("${wallet.rate-limit.enabled}") boolean rateLimited,
            @Value("${wallet.rate-limit.proxy-hops}") int proxyHops) {
        var errors = new ErrorWriter(json);
        // The filters are not beans, so the servlet container does not register them a second time.
        http.addFilterBefore(new OriginFilter(origin, errors), UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new SessionFilter(sessions), OriginFilter.class);
        if (rateLimited) {
            http.addFilterAfter(new RateLimitFilter(errors, proxyHops), SessionFilter.class);
        }
        return http
                // OriginFilter checks every request that can change state, so CSRF tokens add nothing.
                .csrf(csrf -> csrf.disable())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, e) ->
                                errors.write(response, ErrorCode.UNAUTHENTICATED, "Sign in required"))
                        .accessDeniedHandler((request, response, e) ->
                                errors.write(response, ErrorCode.UNAUTHENTICATED, "Sign in required")))
                .authorizeHttpRequests(requests -> requests
                        // Without this, a server error on an open route would be reported as 401.
                        .dispatcherTypeMatchers(DispatcherType.ERROR)
                        .permitAll()
                        .requestMatchers("/actuator/health", "/", "/index.html", "/assets/**", "/favicon.svg",
                                "/api/auth/**")
                        .permitAll()
                        // Nothing else of the actuator, and the error page is only for error dispatches (above).
                        .requestMatchers("/actuator/**", "/error")
                        .denyAll()
                        .anyRequest()
                        .authenticated())
                .build();
    }

    /** There are no passwords. This stops Spring Boot creating a default user and logging its password. */
    @Bean
    UserDetailsService noPasswordUsers() {
        return username -> {
            throw new UsernameNotFoundException("Password sign-in is not supported");
        };
    }
}
