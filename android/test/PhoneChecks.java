package io.github.osamudazai666.skipintro;

import java.util.HexFormat;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;

/** Run with assertions enabled. No Android device or network is needed. */
public final class PhoneChecks {
    public static void main(String[] args) throws Exception {
        Lookup.Times times = new Lookup.Times();
        times.durationMs = 200000;
        assert times.targetAt(12000, 200000) == -1;

        times.introStartMs = 10000;
        times.introEndMs = 40000;
        times.outroStartMs = 160000;
        times.outroEndMs = 190000;
        assert times.targetAt(9999, 200000) == -1;
        assert times.targetAt(10000, 200000) == 40000;
        assert times.targetAt(39500, 200000) == -1;
        assert times.targetAt(170000, 200000) == 190000; // Leave the scene after the credits.
        assert times.targetAt(190001, 200000) == -1;
        assert times.targetAt(12000, 0) == -1;
        assert times.targetAt(12000, 204000) == -1;
        times.outroEndMs = 201000;
        assert times.targetAt(170000, 200000) == -1;

        // An opening without an end stops at the next chapter. Never guess the end of a lone intro.
        String header = "1a45dfa38018538067ff1043a770ff45b9ff";
        String opening = "b68c91810080878585496e74726f";
        String story = "b687918504a817c800"; // 20 s
        String credits = "b692918510c388d0008089858743726564697473"; // 72 s
        HexFormat hex = HexFormat.of();
        Chapters parsed = Chapters.parse(hex.parseHex(header + opening + story + credits));
        assert parsed.starts().equals(List.of(0.0, 20.0, 72.0));
        List<Lookup.Segment> named = parsed.named(90);
        assert named.size() == 2;
        assert named.get(0).type.equals("intro") && named.get(0).end == 20;
        assert named.get(1).type.equals("outro") && named.get(1).start == 72 && named.get(1).end == 90;
        assert Chapters.parse(hex.parseHex(header + opening)).named(90).isEmpty();
        assert Chapters.parse(hex.parseHex(header + "45b9ff".repeat(10000) + opening)).starts().isEmpty();
        assert Chapters.parse(hex.parseHex(header + "b68c9100")).starts().isEmpty();

        for (String row : Files.readAllLines(Path.of("../test/chapter-names.tsv"))) {
            String[] fields = row.split("\t");
            assert "intro".equals(Chapters.typeOf(fields[1])) : row;
            assert "recap".equals(Chapters.typeOf(fields[2])) : row;
            assert "outro".equals(Chapters.typeOf(fields[3])) : row;
            assert "preview".equals(Chapters.typeOf(fields[4])) : row;
        }
        assert Chapters.typeOf("Opening the door") == null;
        List<Lookup.Segment> segments = List.of(
            new Lookup.Segment("recap", 0, 15, "Chapter", 1),
            new Lookup.Segment("intro", 32, 60, "Chapter", 1),
            new Lookup.Segment("outro", 140, 195, "Chapter", 1),
            new Lookup.Segment("preview", 170, 185, "Chapter", 1));
        Lookup.Times cues = Lookup.toTimes(Lookup.merge(List.of(segments), 200), 200000);
        assert cues.targetAt(10000, 200000) == 15000;
        assert "Skip Recap".equals(cues.label(15000));
        assert cues.targetAt(40000, 200000) == 60000;
        assert cues.targetAt(160000, 200000) == 170000;
        assert cues.targetAt(172000, 200000) == 185000;
        assert "Skip Preview".equals(cues.label(185000));
    }
}
