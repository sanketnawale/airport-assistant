package com.cloudnova.airport.passenger.telegram;

import java.util.Locale;
import java.util.Map;

/** Small, explicit en/nl catalogue. Unknown languages fall back to English. */
public final class TelegramMessages {

    private static final Map<String, Map<String, String>> TEXTS = Map.of(
            "en", Map.ofEntries(
                    Map.entry("welcome", "Welcome to the airport flight assistant.\nChoose your language."),
                    Map.entry("choose_language", "Choose your language."),
                    Map.entry("ask_flight", "Send the flight number and date, for example:\nKL1234 2026-11-16\nIf you omit the date, today at the airport is used."),
                    Map.entry("bad_search", "I could not read that. Send a flight number and optional date, for example:\nKL1234 2026-11-16"),
                    Map.entry("not_found", "No flight found for {0} on {1}. Check the number/date, or try the other direction."),
                    Map.entry("search_error", "The flight lookup is temporarily unavailable. Please try again."),
                    Map.entry("multiple", "Found {0} matching flights. Confirm the one you want."),
                    Map.entry("confirm", "Confirm"),
                    Map.entry("cancel", "Cancel"),
                    Map.entry("cancelled", "Cancelled. Send another flight number when ready."),
                    Map.entry("expired", "That selection expired. Search again."),
                    Map.entry("subscribed", "Subscribed. You will receive updates for this flight.\nUse /myflights to see subscriptions or /stop to change them."),
                    Map.entry("already", "You were already subscribed to this flight."),
                    Map.entry("subscribe_error", "Could not subscribe right now. Please try again."),
                    Map.entry("myflights_empty", "You have no active flight subscriptions."),
                    Map.entry("myflights_title", "Your active subscriptions:"),
                    Map.entry("stop_title", "Select a subscription to stop:"),
                    Map.entry("stop", "Stop"),
                    Map.entry("stopped", "Stopped notifications for {0} on {1}."),
                    Map.entry("stop_missing", "That subscription is no longer active."),
                    Map.entry("help", "Commands:\n/start - begin or choose language\n/myflights - list active subscriptions\n/stop - stop a subscription\n\nTo add a flight, send the number and date, e.g. KL1234 2026-11-16."),
                    Map.entry("unknown", "Send /start to begin, /myflights for subscriptions, or a flight number and date to search."),
                    Map.entry("not_started", "Send /start first."),
                    Map.entry("direction_departure", "Departure"),
                    Map.entry("direction_arrival", "Arrival"),
                    Map.entry("status", "Status"),
                    Map.entry("freshness", "Source freshness"),
                    Map.entry("freshness_current", "current"),
                    Map.entry("freshness_stale", "stale"),
                    Map.entry("freshness_retrieval_failed", "last retrieval failed"),
                    Map.entry("freshness_unknown", "unknown"),
                    Map.entry("terminal", "Terminal"),
                    Map.entry("gate", "Gate"),
                    Map.entry("belt", "Baggage belt"),
                    Map.entry("scheduled", "Scheduled"),
                    Map.entry("estimated", "Estimated"),
                    Map.entry("all_times", "All times airport local ({0})."),
                    Map.entry("no_time", "Time not published"),
                    Map.entry("media_processing", "Got it. I am processing the media now. I will send a flight card when it is ready."),
                    Map.entry("media_disabled", "Media processing is not available right now. Send the flight number and date."),
                    Map.entry("media_too_large", "That media is too large. Send a smaller photo or a shorter voice note."),
                    Map.entry("media_too_long", "That voice note is too long. Send a shorter one."),
                    Map.entry("media_unsupported", "I can only process Telegram voice notes and ticket photos."),
                    Map.entry("media_pending", "I am already processing media for this chat. Please wait for the result."),
                    Map.entry("media_rate_limited", "Too many media requests. Please try again later or send the flight number."),
                    Map.entry("media_busy", "Media processing is busy. Please try again later or send the flight number."),
                    Map.entry("media_failed", "I could not process that media. Send the flight number and date, e.g. KL1234 2026-11-16."),
                    Map.entry("media_no_speech", "I could not hear a flight number in that voice note. Send it again or type the flight number and date."),
                    Map.entry("media_unreadable", "I could not read that ticket photo. Send a clearer photo or type the flight number and date."),
                    Map.entry("media_no_text", "I could not find a flight number or date in that media. Send the flight number and date."),
                    Map.entry("media_need_flight", "I could not determine the flight number. Send the flight number and date, e.g. KL1234 2026-11-16."),
                    Map.entry("media_ambiguous_flight", "I found several possible flight numbers. Send the exact flight number and date."),
                    Map.entry("media_need_date", "I found flight {0}, but not its date. Send the date as YYYY-MM-DD."),
                    Map.entry("media_ambiguous_date", "I found flight {0} but several dates. Send the exact travel date as YYYY-MM-DD."),
                    Map.entry("media_other_airport", "This document appears to be for {0}. This assistant is configured for {1} ({2})."),                    Map.entry("request_failed", "Something went wrong. Please try again."),
                    Map.entry("language_en", "English"),
                    Map.entry("language_nl", "Nederlands")),
            "nl", Map.ofEntries(
                    Map.entry("welcome", "Welkom bij de luchthaven-vluchthulp.\nKies je taal."),
                    Map.entry("choose_language", "Kies je taal."),
                    Map.entry("ask_flight", "Stuur het vluchtnummer en de datum, bijvoorbeeld:\nKL1234 2026-11-16\nZonder datum wordt vandaag op de luchthaven gebruikt."),
                    Map.entry("bad_search", "Dat kon ik niet lezen. Stuur een vluchtnummer en eventueel een datum, bijvoorbeeld:\nKL1234 2026-11-16"),
                    Map.entry("not_found", "Geen vlucht gevonden voor {0} op {1}. Controleer nummer/datum of probeer de andere richting."),
                    Map.entry("search_error", "De vluchtzoekopdracht is tijdelijk niet beschikbaar. Probeer het later opnieuw."),
                    Map.entry("multiple", "{0} vluchten gevonden. Bevestig de juiste vlucht."),
                    Map.entry("confirm", "Bevestigen"),
                    Map.entry("cancel", "Annuleren"),
                    Map.entry("cancelled", "Geannuleerd. Stuur gerust een ander vluchtnummer."),
                    Map.entry("expired", "Die selectie is verlopen. Zoek opnieuw."),
                    Map.entry("subscribed", "Aangemeld. Je ontvangt updates voor deze vlucht.\nGebruik /myflights voor je abonnementen of /stop om ze te wijzigen."),
                    Map.entry("already", "Je was al aangemeld voor deze vlucht."),
                    Map.entry("subscribe_error", "Aanmelden lukte nu niet. Probeer het opnieuw."),
                    Map.entry("myflights_empty", "Je hebt geen actieve vluchtupdates."),
                    Map.entry("myflights_title", "Je actieve abonnementen:"),
                    Map.entry("stop_title", "Kies een abonnement om te stoppen:"),
                    Map.entry("stop", "Stoppen"),
                    Map.entry("stopped", "Updates gestopt voor {0} op {1}."),
                    Map.entry("stop_missing", "Dat abonnement is niet meer actief."),
                    Map.entry("help", "Commando's:\n/start - beginnen of taal kiezen\n/myflights - actieve abonnementen\n/stop - een abonnement stoppen\n\nStuur een vluchtnummer en datum om toe te voegen, bijv. KL1234 2026-11-16."),
                    Map.entry("unknown", "Stuur /start om te beginnen, /myflights voor abonnementen, of een vluchtnummer en datum om te zoeken."),
                    Map.entry("not_started", "Stuur eerst /start."),
                    Map.entry("direction_departure", "Vertrek"),
                    Map.entry("direction_arrival", "Aankomst"),
                    Map.entry("status", "Status"),
                    Map.entry("freshness", "Bronactualiteit"),
                    Map.entry("freshness_current", "actueel"),
                    Map.entry("freshness_stale", "verouderd"),
                    Map.entry("freshness_retrieval_failed", "laatste ophalen mislukt"),
                    Map.entry("freshness_unknown", "onbekend"),
                    Map.entry("terminal", "Terminal"),
                    Map.entry("gate", "Gate"),
                    Map.entry("belt", "Bagageband"),
                    Map.entry("scheduled", "Gepland"),
                    Map.entry("estimated", "Verwacht"),
                    Map.entry("all_times", "Alle tijden zijn lokaal op de luchthaven ({0})."),
                    Map.entry("no_time", "Tijd niet gepubliceerd"),
                    Map.entry("media_processing", "Ontvangen. Ik verwerk de media nu. Je krijgt een vluchtkaart zodra die klaar is."),
                    Map.entry("media_disabled", "Mediaverwerking is nu niet beschikbaar. Stuur het vluchtnummer en de datum."),
                    Map.entry("media_too_large", "Die media is te groot. Stuur een kleinere foto of een kortere spraaknotitie."),
                    Map.entry("media_too_long", "Die spraaknotitie is te lang. Stuur een kortere."),
                    Map.entry("media_unsupported", "Ik kan alleen Telegram-spraaknotities en ticketfoto's verwerken."),
                    Map.entry("media_pending", "Ik verwerk al media voor deze chat. Wacht op het resultaat."),
                    Map.entry("media_rate_limited", "Te veel mediaverzoeken. Probeer het later opnieuw of stuur het vluchtnummer."),
                    Map.entry("media_busy", "Mediaverwerking is bezet. Probeer het later opnieuw of stuur het vluchtnummer."),
                    Map.entry("media_failed", "Ik kon die media niet verwerken. Stuur het vluchtnummer en de datum, bijv. KL1234 2026-11-16."),
                    Map.entry("media_no_speech", "Ik hoorde geen vluchtnummer in die spraaknotitie. Stuur hem opnieuw of typ het vluchtnummer en de datum."),
                    Map.entry("media_unreadable", "Ik kon die ticketfoto niet lezen. Stuur een duidelijkere foto of typ het vluchtnummer en de datum."),
                    Map.entry("media_no_text", "Ik vond geen vluchtnummer of datum in die media. Stuur het vluchtnummer en de datum."),
                    Map.entry("media_need_flight", "Ik kon het vluchtnummer niet bepalen. Stuur het vluchtnummer en de datum, bijv. KL1234 2026-11-16."),
                    Map.entry("media_ambiguous_flight", "Ik vond meerdere mogelijke vluchtnummers. Stuur het exacte vluchtnummer en de datum."),
                    Map.entry("media_need_date", "Ik vond vlucht {0}, maar niet de datum. Stuur de datum als YYYY-MM-DD."),
                    Map.entry("media_ambiguous_date", "Ik vond vlucht {0} met meerdere datums. Stuur de exacte reisdatum als YYYY-MM-DD."),
                    Map.entry("media_other_airport", "Dit document lijkt voor {0} te zijn. Deze assistent is ingesteld voor {1} ({2})."),                    Map.entry("request_failed", "Er ging iets mis. Probeer het opnieuw."),
                    Map.entry("language_en", "English"),
                    Map.entry("language_nl", "Nederlands")));

    private TelegramMessages() {
    }

    public static String t(String language, String key, Object... args) {
        Map<String, String> texts = TEXTS.getOrDefault(normalise(language), TEXTS.get("en"));
        String template = texts.getOrDefault(key, TEXTS.get("en").getOrDefault(key, key));
        return args.length == 0 ? template : java.text.MessageFormat.format(template, args);
    }

    public static Locale locale(String language) {
        return "nl".equals(normalise(language)) ? Locale.forLanguageTag("nl") : Locale.ENGLISH;
    }

    public static String normalise(String language) {
        return "nl".equalsIgnoreCase(language) ? "nl" : "en";
    }
}
