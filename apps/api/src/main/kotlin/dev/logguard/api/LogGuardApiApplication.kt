package dev.logguard.api

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@EnableScheduling
class LogGuardApiApplication

fun main(args: Array<String>) = runApplication<LogGuardApiApplication>(*args)

