package com.autoshorts.scraper.config;

import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class StudioSecurity {

    @Bean
    SecurityFilterChain studio(HttpSecurity http, Environment env) throws Exception {
        boolean local = env.getProperty("STUDIO_PASSWORD", "").isBlank();
        if (local && !"127.0.0.1".equals(env.getProperty("server.address"))) {
            throw new IllegalStateException("Set STUDIO_PASSWORD before binding outside localhost");
        }
        // Require a same-origin custom header on writes, including multipart uploads.
        http.csrf(csrf ->
            csrf.ignoringRequestMatchers(request -> "1".equals(request.getHeader("X-AutoShorts")))
        ).authorizeHttpRequests(auth -> {
            if (local) auth.requestMatchers(r -> !Set.of("localhost", "127.0.0.1").contains(r.getServerName()))
                .denyAll()
                .anyRequest()
                .permitAll();
            else auth.anyRequest().authenticated();
        });
        if (!local) http.httpBasic(Customizer.withDefaults());
        return http.build();
    }
}
