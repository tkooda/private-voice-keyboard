package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

public class AccuracyTest {

    /** The text of the former test clip. */
    private static final String CLIP = "In 1913, when Anthony Patch was twenty-five, two years"
            + " were already gone since irony, the Holy Ghost of this later day, had,"
            + " theoretically at least, descended upon him.";

    private static final double EPS = 1e-9;

    private static List<String> words(String... w) {
        return Arrays.asList(w);
    }

    @Test
    public void substitutionIsTheCharacterDistanceOverTheLongerWord() {
        assertEquals(0.25, Accuracy.cost("en", "930", "9:30"), EPS);
        assertEquals(0.25, Accuracy.cost("en", "9:30", "930"), EPS);
        double siobhan = Accuracy.cost("en", "Siobhan", "Shivon");
        assertTrue(siobhan > 0 && siobhan < 1);
        assertEquals(Accuracy.substitution("siobhan", "shivon"), siobhan, EPS);
        assertEquals(1.0, Accuracy.cost("en", "abc", "xyz"), EPS);
        assertEquals(0.0, Accuracy.substitution("same", "same"), EPS);
    }

    @Test
    public void insertionsAndDeletionsCostOne() {
        assertEquals(1.0, Accuracy.cost("en", "a b c d", "a c d"), EPS);
        assertEquals(1.0, Accuracy.cost("en", "a b c d", "a b b c d"), EPS);
        assertEquals(2.0, Accuracy.cost("en", "a b", ""), EPS);
        assertEquals(0.0, Accuracy.cost("en", "", ""), EPS);
        assertEquals(75.0, Accuracy.percent("en", "a b c d", "a c d"), EPS);
        assertEquals(0.0, Accuracy.percent("en", "a b", "x y z w v"), EPS);
    }

    @Test
    public void identicalAfterNormalizationCostsZero() {
        assertEquals(0.0, Accuracy.cost("en", CLIP, "in 1913 when anthony patch was twenty five two"
                + " years were already gone since irony the holy ghost of this later day had"
                + " theoretically at least descended upon him"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "Stop, well-known", "stop well known"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "a\u2014b", "a b"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "caf\u00e9", "CAF\u00c9"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "Don\u2019t", "don't"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "at 9:30 pm", "At 9:30pm."), EPS);
        assertEquals(100.0, Accuracy.percent("en", CLIP, CLIP), EPS);
    }

    @Test
    public void tokens() {
        assertEquals(words("555-0148", "sign", "in"), Accuracy.normalize("555-0148, sign-in"));
        assertEquals(words("9", "am", "a.m.", "dr"), Accuracy.normalize("9am a.m., Dr."));
        assertEquals(words("$12.50", "20%", "3.5"), Accuracy.normalize("($12.50) 20%! 3.5."));
        assertEquals(words("1,250", "14th"), Accuracy.normalize("1,250 14th"));
    }

    @Test
    public void writtenFormIsFullCredit() {
        for (String w : new String[] {"9:30", "555-0148", "example.com", "14th", "a.m.",
                "$12.50", "3.7", "20%"}) {
            assertEquals(w, 0.0, Accuracy.cost("en", "at " + w + " now", "At " + w + ", now"), EPS);
        }
    }

    @Test
    public void lostPunctuationOrSpacingIsThreeQuarterCredit() {
        String[][] pairs = {{"9:30", "930"}, {"555-0199", "5550199"},
                {"example.com", "examplecom"}, {"a.m.", "a m"}, {"p.m.", "p m"},
                {"14th", "14 th"}, {"$12.50", "1250"}, {"30%", "30"}};
        for (String[] p : pairs) {
            assertEquals(p[1], 0.25,
                    Accuracy.cost("en", "at " + p[0] + " now", "at " + p[1] + " now"), EPS);
        }
    }

    @Test
    public void contractionWithoutItsApostropheIsNoCredit() {
        for (String[] p : new String[][] {{"don't", "dont"}, {"they're", "theyre"},
                {"it's", "its"}, {"we'll", "Well"}}) {
            assertEquals(p[1], 1.0, Accuracy.cost("en", p[0], p[1]), EPS);
        }
        // A possessive is no contraction.
        assertEquals(0.25, Accuracy.cost("en", "planet's", "planets"), EPS);
        assertEquals(50.0, Accuracy.percent("en", "it's Mike", "its Mike"), EPS);
    }

    @Test
    public void spokenFormIsHalfCredit() {
        String[][] pairs = {{"9:30", "nine thirty"}, {"9:30", "nine-thirty"},
                {"555-0199", "five five five zero one nine nine"},
                {"555-0199", "five five five oh one nine nine"},
                {"example.com", "example dot com"},
                {"jo.doe@example.com", "jo dot doe at example dot com"},
                {"example.com/info", "example dot com slash info"},
                {"14th", "fourteenth"}, {"2nd", "second"}, {"21st", "twenty-first"},
                {"2031", "twenty thirty one"}, {"2031", "two thousand thirty-one"},
                {"1913", "nineteen thirteen"}, {"3.7", "three point seven"},
                {"$12.50", "twelve dollars and fifty cents"}, {"$12.50", "twelve dollars fifty"},
                {"$341.50", "three hundred and forty-one dollars and fifty cents"},
                {"30%", "thirty percent"}, {"Dr.", "doctor"}, {"CSV", "c s v"},
                {"120", "a hundred and twenty"}, {"1,250", "one thousand two hundred fifty"},
                {"1,250", "twelve fifty"}, {"9:00", "nine"}, {"9:05", "nine oh five"},
                {"F1", "f one"}, {"METI", "m e t i"}, {"71\u00b0", "seventy-one degrees"},
                {"30%", "30 percent"}};
        for (String[] p : pairs) {
            assertEquals(p[1], 0.5,
                    Accuracy.cost("en", "at " + p[0] + " now", "at " + p[1] + " now"), EPS);
        }
        // An "and" at an end is no part of a number.
        assertEquals(1.5, Accuracy.cost("en", "a 3 b", "a three and b"), EPS);
    }

    @Test
    public void writtenFormForSpokenReferenceIsFullCredit() {
        String[][] pairs = {{"20 percent", "20%"}, {"twenty percent", "20%"},
                {"Twentieth", "20th"}, {"fourteenth", "14th"}, {"twenty-five", "25"},
                {"two", "2"}, {"72 degrees", "72\u00b0"}, {"twelve dollars", "$12"},
                {"12 dollars and 50 cents", "$12.50"}, {"nine thirty", "9:30"},
                {"example dot com", "example.com"}};
        for (String[] p : pairs) {
            assertEquals(p[1], 0.0,
                    Accuracy.cost("en", "at " + p[0] + " now", "at " + p[1] + " now"), EPS);
        }
        assertEquals(100.0, Accuracy.percent("en", "A full 20 percent of", "a full 20% of"), EPS);
        // A spoken form that is only letters keeps its credit.
        assertEquals(0.5, Accuracy.cost("en", "doctor", "Dr."), EPS);
    }

    @Test
    public void spokenReferenceExpectsTheWrittenForm() {
        assertEquals(50.0, Accuracy.percent("en", "20 percent", "20 percent"), EPS);
        assertEquals(50.0, Accuracy.percent("en", "Twentieth", "twentieth"), EPS);
        assertEquals(100.0, Accuracy.percent("en", "Twentieth", "20th"), EPS);
        assertEquals(50.0, Accuracy.percent("en", "seventy-two degrees", "72 degrees"), EPS);
        assertEquals(50.0,
                Accuracy.percent("en", "12 dollars and 50 cents", "twelve dollars fifty"), EPS);
        assertEquals(50.0, Accuracy.percent("en", "twenty first", "twenty-first"), EPS);
        assertEquals(2.0, Accuracy.cost("en", "at 9 a m", "at 9 a m"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "at 9 a m", "at 9 AM"), EPS);
        // Plain cardinals stay as they are.
        assertEquals(0.0, Accuracy.cost("en", "two cords", "two cords"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "two cords", "2 cords"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "a m", "a m"), EPS);
        List<Accuracy.Op> ops =
                Accuracy.ops("en", "about 20 percent under", "about 20 percent under");
        assertEquals("20%", ops.get(1).ref);
        assertEquals("20 percent", ops.get(1).hyp);
        assertEquals(1, ops.get(1).words);
        assertEquals(0.5, ops.get(1).cost, EPS);
    }

    @Test
    public void amAndPmWithOrWithoutDotsAreFullCredit() {
        for (String ref : new String[] {"a.m.", "p.m."}) {
            String bare = ref.replace(".", "");
            for (String hyp : new String[] {bare, bare.toUpperCase(), ref.toUpperCase(), ref}) {
                assertEquals(hyp, 0.0, Accuracy.cost("en", "at 9 " + ref, "at 9 " + hyp), EPS);
            }
            // A spaced one is no credit for the time (timeWithAmPmInMixedCaseOrSpacedIsNoCredit).
            assertEquals(2.0, Accuracy.cost("en", "at 9 " + ref, "at 9 " + bare.charAt(0) + " m"),
                    EPS);
        }
        assertEquals(0.0, Accuracy.cost("en", "by 11:35 pm.", "by 11:35 p.m."), EPS);
    }

    @Test
    public void otherFormsAreTheCharacterDistance() {
        assertEquals(Accuracy.substitution("9:30", "9:31"), Accuracy.cost("en", "9:30", "9:31"),
                EPS);
        assertEquals(Accuracy.substitution("a.m.", "pm"), Accuracy.cost("en", "a.m.", "pm"), EPS);
    }

    /** The recording script as written, one string per sentence. */
    private static List<String> script() throws IOException {
        String xml = new String(Files.readAllBytes(
                Paths.get("src/main/res/values/recording_script.xml")), StandardCharsets.UTF_8);
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("<item>(.*?)</item>").matcher(xml);
        while (m.find()) out.add(m.group(1).replace("\\'", "'").replace("\\u00B0", "\u00b0"));
        return out;
    }

    @Test
    public void recordingScript() throws IOException {
        String script = String.join(" ", script());
        // The script is in written form, so it matches itself exactly.
        assertEquals(0.0, Accuracy.cost("en", script, script), EPS);
        String spoken = "Hi Siobhan, it's Mike. Confirming Sunday, March fourteenth, twenty"
                + " twenty seven, at nine thirty a m on the second floor, three point seven miles"
                + " past exit twelve. Can you bring the projector, two cords, the sign-in sheet,"
                + " and markers? Doctor Lopez's team says they're coming too, so expect one"
                + " hundred twenty people, down from twelve hundred fifty last year. Their order"
                + " of fifteen pizzas came to three hundred forty two dollars and fifty cents,"
                + " about twenty percent under budget! It's seventy two degrees, so it won't get"
                + " too warm. The door locks at five p m, and its alarm resets in three to five"
                + " minutes. Call five five five zero one four eight, read the p d f at example"
                + " dot com slash rsvp, or email mike dot chen at example dot com. Let's plan a"
                + " half-hour follow-up there.";
        int n = Accuracy.words("en", script);
        // Read aloud: the owner's credits of CreditOverrides where set, else 0.5
        // ("second", "Doctor", "twelve hundred fifty").
        assertEquals(22.25, Accuracy.cost("en", script, spoken), EPS);
        assertEquals(100 * (1 - 22.25 / n), Accuracy.percent("en", script, spoken), EPS);
    }

    @Test
    public void translatedScriptsReadAsWrittenScoreFull() throws Exception {
        for (String lang : Recording.LANGUAGES) {
            List<String> script = RecordingTest.script(lang.equals("en") ? "values"
                    : "values-" + lang);
            List<String[]> clips = new ArrayList<>();
            for (String s : script) {
                assertEquals(s, 100.0, Accuracy.percent(lang, s, s), EPS);
                clips.add(new String[] {s, s});
            }
            assertEquals(lang, 100.0, Accuracy.percent(lang, clips), EPS);
        }
    }

    @Test
    public void spokenFormsAndCreditsOnlyForEnglish() {
        // The English tier: spoken words, written forms, contractions, credits.
        assertEquals(0.5, Accuracy.cost("en", "Dr. Lopez", "Doctor Lopez"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "five percent", "5%"), EPS);
        assertEquals(1.0, Accuracy.cost("en", "don't", "dont"), EPS);
        assertEquals(0.75, Accuracy.cost("en", "20 percent", "20"), EPS);
        // Another language: as written, punctuation, else the character distance.
        assertEquals(Accuracy.substitution("dr", "doctor"),
                Accuracy.cost("de", "Dr. Lopez", "Doctor Lopez"), EPS);
        assertEquals(0.25, Accuracy.cost("fr", "c'est", "cest"), EPS);
        assertEquals(0.25, Accuracy.cost("de", "9:30", "930"), EPS);
        assertEquals(1.0, Accuracy.cost("de", "20 Prozent", "20"), EPS);
        assertEquals(2, Accuracy.words("de", "20 percent"));
        assertEquals(1, Accuracy.words("en", "20 percent"));
    }

    @Test
    public void emailsAndUrlsKeepTheirPunctuation() {
        assertEquals(words("mail", "jo.doe@example.com"),
                Accuracy.normalize("Mail jo.doe@example.com."));
        assertEquals(words("https://example.com/a-b"),
                Accuracy.normalize("(https://example.com/a-b)"));
        assertEquals(words("www.example.com"), Accuracy.normalize("www.example.com,"));
    }

    @Test
    public void testClip() {
        assertEquals(29, Accuracy.words("en", CLIP));
        // The year in words: half of one word.
        assertEquals(0.5, Accuracy.cost("en", CLIP, CLIP.replace("1913", "nineteen thirteen")),
                EPS);
        // One letter pair swapped: 2 of 5 letters.
        assertEquals(0.4, Accuracy.cost("en", CLIP, CLIP.replace("Patch", "Pacht")), EPS);
        assertEquals(100 * (1 - 0.4 / 29),
                Accuracy.percent("en", CLIP, CLIP.replace("Patch", "Pacht")), EPS);
    }

    @Test
    public void clipsSumCostAndWords() {
        List<String[]> clips = Arrays.asList(
                new String[] {"a b c d", "a c d"},                // cost 1, 4 words
                new String[] {"at 930", "at 9:30"},               // cost 0.25, 2 words
                new String[] {"one two three four", "1 2 3 4"});  // cost 0, 4 words
        assertEquals(100 * (1 - 1.25 / 10), Accuracy.percent("en", clips), EPS);
        assertEquals(Accuracy.percent("en", "a b", "a b"),
                Accuracy.percent("en", Collections.singletonList(new String[] {"a b", "a b"})),
                EPS);
        // A clip without reference words adds only its cost.
        assertEquals(50.0, Accuracy.percent("en", Arrays.asList(new String[] {"a b", "a b"},
                new String[] {"", "x"})), EPS);
    }

    @Test
    public void emptyOrMissingText() {
        assertEquals(-1, Accuracy.percent("en", "", "anything"), EPS);
        assertEquals(-1, Accuracy.percent("en", null, null), EPS);
        assertEquals(-1, Accuracy.percent("en", "...", "a"), EPS);
        assertEquals(-1, Accuracy.percent("en", Collections.<String[]>emptyList()), EPS);
        assertEquals(0, Accuracy.percent("en", "a", null), EPS);
        assertEquals(0, Accuracy.words("en", null));
        assertEquals(0, Accuracy.words("en", " ,.- "));
    }

    @Test
    public void longNumeralsAreWords() {
        assertEquals(0.0, Accuracy.cost("en", "12345678901234567890", "12345678901234567890"), EPS);
        assertEquals(0.05, Accuracy.cost("en", "12345678901234567890", "12345678901234567891"),
                EPS);
    }

    @Test
    public void opsSumToTheCost() throws IOException {
        String script = String.join(" ", script());
        String[][] pairs = {{CLIP, CLIP.replace("Patch", "Pacht")},
                {CLIP, CLIP.replace("1913", "nineteen thirteen")}, {"a b c d", "a c d"},
                {"a b c d", "a b b c d"}, {"a b", ""}, {"", "x"}, {"", ""}, {"a b", "x y z w v"},
                {"A full 20 percent of", "a full 20% of"}, {"twenty-five years", "25 years"},
                {"a 3 b", "a three and b"}, {"at 9:30 now", "at 930 now"},
                {"Siobhan", "Shivon"}, {"$12.50", "twelve dollars and fifty cents"},
                {script, script}, {script, CLIP}};
        for (String[] p : pairs) {
            double cost = 0;
            int words = 0;
            for (Accuracy.Op op : Accuracy.ops("en", p[0], p[1])) {
                cost += op.cost;
                words += op.words;
            }
            assertEquals(p[1], Accuracy.cost("en", p[0], p[1]), cost, 0);
            assertEquals(p[1], Accuracy.words("en", p[0]), words);
        }
    }

    @Test
    public void opsNameTheWords() {
        List<Accuracy.Op> ops = Accuracy.ops("en", "At 9:30, Anthony", "at nine thirty Antony um");
        assertEquals(4, ops.size());
        assertEquals("At", ops.get(0).ref);
        assertEquals(0.0, ops.get(0).cost, 0);
        assertEquals("9:30", ops.get(1).ref);
        assertEquals("nine thirty", ops.get(1).hyp);
        assertEquals(0.5, ops.get(1).cost, EPS);
        assertEquals("Anthony", ops.get(2).ref);
        assertEquals("Antony", ops.get(2).hyp);
        assertEquals("", ops.get(3).ref);
        assertEquals("um", ops.get(3).hyp);
        assertEquals(0, ops.get(3).words);
        // Several reference words as one token.
        ops = Accuracy.ops("en", "twenty-five years", "25 years");
        assertEquals("twenty five", ops.get(0).ref);
        assertEquals(2, ops.get(0).words);
        assertEquals(0.0, ops.get(0).cost, EPS);
    }

    /** The credits the owner set: reference, hypothesis, credit in percent. */
    private static final String[][] OWNER_CREDITS = {
                {"20 percent", "20", "25"},
                {"20 percent", "twenty percent", "25"},
                {"20 percent", "Twenty Percent", "25"},
                {"20 percent", "20 Percent", "25"},
                {"20 percent", "20 PERCENT", "0"},
                {"planet's", "planet s", "25"},
                {"11:35 pm", "11:35 Pm", "25"},
                {"11:35 pm", "11:35 P.m.", "25"},
                {"11:35 pm", "11:35 pM", "0"},
                {"11:35 pm", "11:35 p.M.", "0"},
                {"11:35 pm", "11.35 pm", "50"},
                {"11:35 pm", "1135 pm", "50"},
                {"11:35 pm", "11 35 pm", "25"},
                {"11:35 pm", "eleven thirty five pm", "0"},
                {"11:35 pm", "eleven thirty-five p.m.", "0"},
                {"non-serious.", "non serious", "75"},
                {"non-serious.", "Non-Serious", "50"},
                {"non-serious.", "nonserious", "25"},
                {"Twentieth", "20 th", "50"},
                {"15 meters", "15 m", "100"},
                {"15 meters", "15m", "100"},
                {"15 meters", "1 5 meters", "0"},
                {"doesn't", "doesnt", "0"},
                {"it's", "its", "0"},
                {"Siobhan", "Siobahn", "100"},
                {"it's Mike", "its Mike", "50"},
                {"it's Mike", "it's Myke", "50"},
                {"it's Mike", "it's Mic", "25"},
                {"March 14th", "March 14 th", "25"},
                {"March 14th", "March 14", "25"},
                {"March 14th", "March fourteenth", "25"},
                {"March 14th", "March Fourteenth", "25"},
                {"March 14th", "March the 14th", "25"},
                {"2027", "2,027", "0"},
                {"2027", "twenty twenty seven", "0"},
                {"2027", "twenty twenty-seven", "0"},
                {"2027", "two thousand twenty seven", "0"},
                {"2027", "two thousand and twenty-seven", "0"},
                {"2027", "20 27", "0"},
                {"2027", "'27", "25"},
                {"9:30 a.m.", "9:30 Am", "25"},
                {"9:30 a.m.", "9:30 A.m.", "25"},
                {"9:30 a.m.", "9:30 aM", "0"},
                {"9:30 a.m.", "9:30 a.M.", "0"},
                {"9:30 a.m.", "930 am", "25"},
                {"9:30 a.m.", "9 30 am", "25"},
                {"9:30 a.m.", "9.30 am", "25"},
                {"9:30 a.m.", "9:30 a m", "0"},
                {"9:30 a.m.", "9:30 A m", "0"},
                {"9:30 a.m.", "nine thirty a.m.", "0"},
                {"9:30 a.m.", "nine thirty am", "0"},
                {"9:30 a.m.", "nine thirty a m", "0"},
                {"9:30 a.m.", "9:30", "0"},
                {"2nd floor", "2 nd floor", "50"},
                {"2nd floor", "2 floor", "0"},
                {"3.7 miles", "3,7 miles", "50"},
                {"3.7 miles", "37 miles", "25"},
                {"3.7 miles", "3 7 miles", "0"},
                {"3.7 miles", "three point seven miles", "0"},
                {"3.7 miles", "3 point 7 miles", "0"},
                {"3.7 miles", "3.7 mi", "75"},
                {"exit 12", "exit twelve", "50"},
                {"exit 12", "exit 1 2", "0"},
                {"two cords", "two chords", "25"},
                {"two cords", "to cords", "25"},
                {"two cords", "too cords", "25"},
                {"sign-in", "signin", "100"},
                {"Dr. Lopez's", "Dr. Lopezs", "50"},
                {"Dr. Lopez's", "Dr. Lopez", "50"},
                {"Dr. Lopez's", "Doc Lopez's", "25"},
                {"they're", "theyre", "0"},
                {"they're", "there", "0"},
                {"they're", "their", "0"},
                {"120 people", "one hundred twenty people", "50"},
                {"120 people", "a hundred and twenty people", "50"},
                {"120 people", "one hundred and twenty people", "50"},
                {"120 people", "120", "25"},
                {"120 people", "1 20 people", "0"},
                {"120 people", "12 0 people", "0"},
                {"1,250", "1250", "100"},
                {"1,250", "1 250", "0"},
                {"1,250", "1.250", "0"},
                {"1,250", "12 50", "0"},
                {"15 pizzas", "fifteen pizzas", "50"},
                {"15 pizzas", "50 pizzas", "0"},
                {"15 pizzas", "1 5 pizzas", "0"},
                {"$342.50", "$342.5", "25"},
                {"$342.50", "$342,50", "0"},
                {"$342.50", "342.50", "0"},
                {"$342.50", "$34250", "0"},
                {"$342.50", "342.50$", "0"},
                {"$342.50", "$342", "0"},
                {"$342.50", "342 dollars and 50 cents", "0"},
                {"$342.50", "three hundred forty two dollars and fifty cents", "0"},
                {"$342.50", "three hundred and forty-two dollars and fifty cents", "0"},
                {"$342.50", "three hundred forty-two dollars fifty", "0"},
                {"$342.50", "USD 342.50", "100"},
                {"20%", "20", "0"},
                {"20%", "20 percent", "25"},
                {"20%", "twenty percent", "25"},
                {"20%", "Twenty Percent", "25"},
                {"20%", "20 Percent", "25"},
                {"20%", "20 PERCENT", "0"},
                {"72\u00b0", "72\u00b0F", "100"},
                {"72\u00b0", "72 degrees", "100"},
                {"72\u00b0", "seventy-two degrees", "25"},
                {"72\u00b0", "seventy two degrees", "25"},
                {"72\u00b0", "72 Degrees", "100"},
                {"won't", "wont", "0"},
                {"5 p.m.", "5 Pm", "25"},
                {"5 p.m.", "5 P.m.", "25"},
                {"5 p.m.", "5 pM", "0"},
                {"5 p.m.", "5 p.M.", "0"},
                {"5 p.m.", "5 p m", "0"},
                {"5 p.m.", "5 P m", "0"},
                {"5 p.m.", "5:00 p.m.", "100"},
                {"5 p.m.", "5:00 pm", "100"},
                {"5 p.m.", "five p.m.", "0"},
                {"5 p.m.", "five pm", "0"},
                {"5 p.m.", "five p m", "0"},
                {"5 p.m.", "5 o'clock", "0"},
                {"5 p.m.", "5", "0"},
                {"3 to 5 minutes", "3 to five minutes", "25"},
                {"3 to 5 minutes", "3 - 5 minutes", "100"},
                {"3 to 5 minutes", "three to five minutes", "25"},
                {"3 to 5 minutes", "3 2 5 minutes", "0"},
                {"3 to 5 minutes", "three-to-five minutes", "25"},
                {"3 to 5 minutes", "3-5 minutes", "100"},
                {"555-0148", "555-148", "0"},
                {"555-0148", "5550148", "50"},
                {"555-0148", "555 0148", "50"},
                {"555-0148", "five five five zero one four eight", "0"},
                {"555-0148", "five five five oh one four eight", "0"},
                {"555-0148", "five five five, zero one four eight", "0"},
                {"PDF", "Pdf", "75"},
                {"PDF", "P.D.F.", "50"},
                {"PDF", "PDFs", "50"},
                {"PDF", "P.d.f.", "25"},
                {"PDF", "P D F", "25"},
                {"PDF", "p d f", "25"},
                {"example.com/rsvp", "Example.com/RSVP", "75"},
                {"example.com/rsvp", "example.com/RSVP", "75"},
                {"example.com/rsvp", "www.example.com/rsvp", "50"},
                {"example.com/rsvp", "example.com / rsvp", "50"},
                {"example.com/rsvp", "examplecom/rsvp", "0"},
                {"example.com/rsvp", "example.comrsvp", "0"},
                {"example.com/rsvp", "example.com", "0"},
                {"example.com/rsvp", "https://example.com/rsvp", "100"},
                {"example.com/rsvp", "example dot com slash rsvp", "0"},
                {"example.com/rsvp", "example.com slash rsvp", "0"},
                {"mike.chen@example.com", "mikechen@example.com", "25"},
                {"mike.chen@example.com", "mike.chen@examplecom", "25"},
                {"mike.chen@example.com", "mike dot chen at example dot com", "0"},
                {"mike.chen@example.com", "Mike dot Chen at example dot com", "0"},
                {"mike.chen@example.com", "mike.chen at example.com", "25"},
                {"Let's", "Lets", "0"},
                {"half-hour follow-up", "1/2-hour follow-up", "100"},
                {"half-hour follow-up", "30-minute follow-up", "25"},
                {"half-hour follow-up", "halfhour followup", "0"},
    };

    @Test
    public void ownerCredits() {
        for (String[] c : OWNER_CREDITS) {
            assertEquals(c[0] + " -> " + c[1], Double.parseDouble(c[2]),
                    Accuracy.percent("en", c[0], c[1]), 0.05);
        }
        // In a longer text too, and the errors name the whole run at its credit.
        List<Accuracy.Op> ops = Accuracy.ops("en", "Call at 9:30 a.m. now", "call at 9 30 am now");
        assertEquals(4, ops.size());
        assertEquals("9:30 a.m.", ops.get(2).ref);
        assertEquals("9 30 am", ops.get(2).hyp);
        assertEquals(2, ops.get(2).words);
        assertEquals(1.5, ops.get(2).cost, EPS);
        // A credit of 100 is exact; another case is no override.
        assertEquals(0.0, Accuracy.cost("en", "about 72\u00b0 out", "about 72 degrees out"), EPS);
        assertEquals(0.5, Accuracy.cost("en", "about 72\u00b0 out", "about 72 DEGREES out"), EPS);
    }

    @Test
    public void timeWithAmPmInMixedCaseOrSpacedIsNoCredit() {
        for (String h : new String[] {"7:15 aM", "7:15 a.M.", "7:15 a m", "7:15 A m",
                "7:15 a M", "7:15 A M"}) {
            assertEquals(h, 2.0, Accuracy.cost("en", "at 7:15 a.m. now", "at " + h + " now"), EPS);
        }
        assertEquals(0.0, Accuracy.cost("en", "at 7:15 a.m. now", "at 7:15 AM now"), EPS);
        assertEquals(0.0, Accuracy.cost("en", "at 7:15 a.m. now", "at 7:15 Am now"), EPS);
        assertEquals(2.0, Accuracy.cost("en", "at 7 pm", "at 7 pM"), EPS);
        assertEquals(0.0, Accuracy.percent("en", "7 pm", "7 p m"), EPS);
        // Not after a number: not a time.
        assertEquals(0.25, Accuracy.cost("en", "I am", "I a m"), EPS);
    }

    @Test
    public void oneDollarIsSingular() {
        // The one form of the tokenizer patterns that the other tests do not reach.
        assertEquals(0.5, Accuracy.cost("en", "$1", "one dollar"), EPS);
        assertTrue(Accuracy.cost("en", "$1", "one dollars") > 0.5);
        assertTrue(Accuracy.cost("en", "$2", "two dollar") > 0.5);
    }

    @Test
    public void moneyWithNoDigitBeforeTheDotIsScored() {
        // Threw NumberFormatException on Integer.parseInt("").
        double percent = Accuracy.percent("en", "fifty cents", "$,.50");
        assertTrue(percent >= 0 && percent <= 100);
    }
}
