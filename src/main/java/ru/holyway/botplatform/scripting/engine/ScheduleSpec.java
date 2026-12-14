package ru.holyway.botplatform.scripting.engine;

import org.springframework.scheduling.Trigger;

public record ScheduleSpec(Trigger trigger, String description) {
}
