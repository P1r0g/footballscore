package edu.rutmiit.demo.demorest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.hateoas.config.EnableHypermediaSupport;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(
        scanBasePackages = {
                "edu.rutmiit.demo.demorest",
                "edu.rutmiit.demo.footballscoreapicontract",
                "edu.rutmiit.demo.events"
        }
)
@EnableScheduling
@EnableHypermediaSupport(
        type = EnableHypermediaSupport.HypermediaType.HAL
)
public class DemoRestApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoRestApplication.class, args);
    }
}