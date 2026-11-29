package com.clingrove.dev.echo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

/** Dev-only echo upstream for the gateway. Never deployed or published. */
@SpringBootApplication
@EnableMethodSecurity
public class EchoStubApplication {

    public static void main(String[] args) {
        SpringApplication.run(EchoStubApplication.class, args);
    }
}
