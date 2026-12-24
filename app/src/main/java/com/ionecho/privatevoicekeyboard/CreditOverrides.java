package com.ionecho.privatevoicekeyboard;

import java.util.HashMap;
import java.util.Map;

/**
 * Credits in percent set by hand for hypothesis texts of reference texts of
 * the test clips and the recording script, where the rules of
 * {@link Accuracy} give another. Texts are as written and case-sensitive,
 * without spaces and sentence punctuation at their ends
 * ({@link Accuracy#span}).
 */
final class CreditOverrides {

    /** The credit of each hypothesis text of each reference text. */
    static final Map<String, Map<String, Double>> HYPOTHESES = new HashMap<>();

    private CreditOverrides() {}

    private static void set(String reference, String hypothesis, double credit) {
        String r = Accuracy.span(reference);
        Map<String, Double> hyps = HYPOTHESES.get(r);
        if (hyps == null) HYPOTHESES.put(r, hyps = new HashMap<>());
        hyps.put(Accuracy.span(hypothesis), credit);
    }

    static {
        // FLEURS
        set("20 percent", "20", 25);
        set("20 percent", "twenty percent", 25);
        set("20 percent", "Twenty Percent", 25);
        set("20 percent", "20 Percent", 25);
        set("20 percent", "20 PERCENT", 0);
        set("planet's", "planet s", 25);
        set("11:35 pm", "11:35 Pm", 25);
        set("11:35 pm", "11:35 P.m.", 25);
        set("11:35 pm", "11:35 pM", 25);
        set("11:35 pm", "11:35 p.M.", 25);
        set("11:35 pm", "11.35 pm", 50);
        set("11:35 pm", "1135 pm", 50);
        set("11:35 pm", "11 35 pm", 25);
        set("11:35 pm", "eleven thirty five pm", 0);
        set("11:35 pm", "eleven thirty-five p.m.", 0);
        set("non-serious.", "non serious", 75);
        set("non-serious.", "Non-Serious", 50);
        set("non-serious.", "nonserious", 25);
        set("Twentieth", "20 th", 50);
        set("15 meters", "15 m", 100);
        set("15 meters", "15m", 100);
        set("15 meters", "1 5 meters", 0);
        // Recording script
        set("Siobhan", "Siobahn", 100);
        set("it's Mike", "it's Myke", 50);
        set("it's Mike", "it's Mic", 25);
        set("March 14th", "March 14 th", 25);
        set("March 14th", "March 14", 25);
        set("March 14th", "March fourteenth", 25);
        set("March 14th", "March Fourteenth", 25);
        set("March 14th", "March the 14th", 25);
        set("2027", "2,027", 0);
        set("2027", "twenty twenty seven", 0);
        set("2027", "twenty twenty-seven", 0);
        set("2027", "two thousand twenty seven", 0);
        set("2027", "two thousand and twenty-seven", 0);
        set("2027", "20 27", 0);
        set("2027", "'27", 25);
        set("9:30 a.m.", "9:30 Am", 25);
        set("9:30 a.m.", "9:30 A.m.", 25);
        set("9:30 a.m.", "9:30 aM", 25);
        set("9:30 a.m.", "9:30 a.M.", 25);
        set("9:30 a.m.", "930 am", 25);
        set("9:30 a.m.", "9 30 am", 25);
        set("9:30 a.m.", "9.30 am", 25);
        set("9:30 a.m.", "9:30 a m", 25);
        set("9:30 a.m.", "9:30 A m", 25);
        set("9:30 a.m.", "nine thirty a.m.", 0);
        set("9:30 a.m.", "nine thirty am", 0);
        set("9:30 a.m.", "nine thirty a m", 0);
        set("9:30 a.m.", "9:30", 0);
        set("2nd floor", "2 nd floor", 50);
        set("2nd floor", "2 floor", 0);
        set("3.7 miles", "3,7 miles", 50);
        set("3.7 miles", "37 miles", 25);
        set("3.7 miles", "3 7 miles", 0);
        set("3.7 miles", "three point seven miles", 0);
        set("3.7 miles", "3 point 7 miles", 0);
        set("3.7 miles", "3.7 mi", 75);
        set("exit 12", "exit twelve", 50);
        set("exit 12", "exit 1 2", 0);
        set("two cords", "two chords", 25);
        set("two cords", "to cords", 25);
        set("two cords", "too cords", 25);
        set("sign-in", "signin", 100);
        set("Dr. Lopez's", "Dr. Lopezs", 50);
        set("Dr. Lopez's", "Dr. Lopez", 50);
        set("Dr. Lopez's", "Doc Lopez's", 25);
        set("they're", "there", 0);
        set("they're", "their", 0);
        set("120 people", "one hundred twenty people", 50);
        set("120 people", "a hundred and twenty people", 50);
        set("120 people", "one hundred and twenty people", 50);
        set("120 people", "120", 25);
        set("120 people", "1 20 people", 0);
        set("120 people", "12 0 people", 0);
        set("1,250", "1250", 100);
        set("1,250", "1 250", 0);
        set("1,250", "1.250", 0);
        set("1,250", "12 50", 0);
        set("15 pizzas", "fifteen pizzas", 50);
        set("15 pizzas", "50 pizzas", 0);
        set("15 pizzas", "1 5 pizzas", 0);
        set("$342.50", "$342.5", 25);
        set("$342.50", "$342,50", 0);
        set("$342.50", "342.50", 0);
        set("$342.50", "$34250", 0);
        set("$342.50", "342.50$", 0);
        set("$342.50", "$342", 0);
        set("$342.50", "342 dollars and 50 cents", 0);
        set("$342.50", "three hundred forty two dollars and fifty cents", 0);
        set("$342.50", "three hundred and forty-two dollars and fifty cents", 0);
        set("$342.50", "three hundred forty-two dollars fifty", 0);
        set("$342.50", "USD 342.50", 100);
        set("20%", "20", 0);
        set("20%", "20 percent", 25);
        set("20%", "twenty percent", 25);
        set("20%", "Twenty Percent", 25);
        set("20%", "20 Percent", 25);
        set("20%", "20 PERCENT", 0);
        set("72\u00b0", "72\u00b0F", 100);
        set("72\u00b0", "72 degrees", 100);
        set("72\u00b0", "seventy-two degrees", 25);
        set("72\u00b0", "seventy two degrees", 25);
        set("72\u00b0", "72 Degrees", 100);
        set("5 p.m.", "5 Pm", 25);
        set("5 p.m.", "5 P.m.", 25);
        set("5 p.m.", "5 pM", 0);
        set("5 p.m.", "5 p.M.", 0);
        set("5 p.m.", "5 p m", 0);
        set("5 p.m.", "5 P m", 0);
        set("5 p.m.", "5:00 p.m.", 100);
        set("5 p.m.", "5:00 pm", 100);
        set("5 p.m.", "five p.m.", 0);
        set("5 p.m.", "five pm", 0);
        set("5 p.m.", "five p m", 0);
        set("5 p.m.", "5 o'clock", 0);
        set("5 p.m.", "5", 0);
        set("3 to 5 minutes", "3 to five minutes", 25);
        set("3 to 5 minutes", "3 - 5 minutes", 100);
        set("3 to 5 minutes", "three to five minutes", 25);
        set("3 to 5 minutes", "3 2 5 minutes", 0);
        set("3 to 5 minutes", "three-to-five minutes", 25);
        set("3 to 5 minutes", "3-5 minutes", 100);
        set("555-0148", "555-148", 0);
        set("555-0148", "5550148", 50);
        set("555-0148", "555 0148", 50);
        set("555-0148", "five five five zero one four eight", 0);
        set("555-0148", "five five five oh one four eight", 0);
        set("555-0148", "five five five, zero one four eight", 0);
        set("PDF", "Pdf", 75);
        set("PDF", "P.D.F.", 50);
        set("PDF", "PDFs", 50);
        set("PDF", "P.d.f.", 25);
        set("PDF", "P D F", 25);
        set("PDF", "p d f", 25);
        set("example.com/rsvp", "Example.com/RSVP", 75);
        set("example.com/rsvp", "example.com/RSVP", 75);
        set("example.com/rsvp", "www.example.com/rsvp", 50);
        set("example.com/rsvp", "example.com / rsvp", 50);
        set("example.com/rsvp", "examplecom/rsvp", 0);
        set("example.com/rsvp", "example.comrsvp", 0);
        set("example.com/rsvp", "example.com", 0);
        set("example.com/rsvp", "https://example.com/rsvp", 100);
        set("example.com/rsvp", "example dot com slash rsvp", 0);
        set("example.com/rsvp", "example.com slash rsvp", 0);
        set("mike.chen@example.com", "mikechen@example.com", 25);
        set("mike.chen@example.com", "mike.chen@examplecom", 25);
        set("mike.chen@example.com", "mike dot chen at example dot com", 0);
        set("mike.chen@example.com", "Mike dot Chen at example dot com", 0);
        set("mike.chen@example.com", "mike.chen at example.com", 25);
        set("Let's", "Lets", 25);
        set("half-hour follow-up", "1/2-hour follow-up", 100);
        set("half-hour follow-up", "30-minute follow-up", 25);
        set("half-hour follow-up", "halfhour followup", 0);
    }
}
