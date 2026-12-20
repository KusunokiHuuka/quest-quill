package dev.questquill.core.prompt;

/** A term pair passed to PLaMo 3's glossary slot. */
public record GlossaryEntry(String source, String target) {
}
