// nexxo-fp: bcac149c
plugins {
	java
	id("org.springframework.boot") version "4.1.3"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "app"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-database-postgresql")
	implementation("org.mybatis.spring.boot:mybatis-spring-boot-starter:4.1.0")
	implementation("com.yubico:webauthn-server-core:2.10.1")
	implementation("com.fasterxml.jackson.core:jackson-core")
	implementation("com.bucket4j:bucket4j_jdk17-core:8.23.0")
	runtimeOnly("org.postgresql:postgresql")
	testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.mybatis.spring.boot:mybatis-spring-boot-starter-test:4.1.0")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
}

tasks.register<JavaExec>("reconcile") {
	group = "verification"
	description = "Checks account balances against ledger entries"
	classpath = sourceSets["main"].runtimeClasspath
	mainClass = "app.wallet.ledger.Reconcile"
}
