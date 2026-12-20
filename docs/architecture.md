# How HDYN works

## Tracking: cheap at rest, precise only while travelling
Lessons taken from rwilco (battery) and znhr (reliability).

| State | What runs | Cost |
|---|---|---|
| At a stay | Geofence EXIT r=150 m around the stay (Play Services), activity transitions (WALKING/RUNNING/ON_BICYCLE/IN_VEHICLE/STILL enter), watchdog every 30 min (cached position, else one Wi-Fi/cell fix) | ~0: no GPS, no polling |
| Something said "moving" | `TrackingService` PROBE: Wi-Fi/cell every 15 s, max 5 min | small; after 2 empty probes in an hour, walking events are ignored for that hour (the geofence still works) |
| Departure confirmed | TRACK: GPS every 10 s until arrival; no fix for 3 min (metro) → Wi-Fi/cell every 30 s; below 20 % battery or past the daily GPS budget → Wi-Fi/cell only | the only real cost, bounded by `gpsBudgetMin` and logged per day in `BatteryLedger` |

Starting the foreground service from the background is allowed by Android for geofence and activity
transition events and for apps exempt from battery optimisation (the setup asks for it). The service,
the geofence and the activity registration are re-armed at boot, after an app update and by the watchdog
(Play Services drops them on its own updates). Pausing tracking removes all of them.

## Detection (`core/detect/TripDetector`)
A pure state machine over fixes (accuracy ≤ 150 m): UNKNOWN → STAYING → MOVING → STAYING.
- Departure: a fix farther than 150 m + its accuracy from the stay. **Dated backwards** to the activity
  that said "moving" (± 1 min) or to the last time the phone was seen at the stay; the doubt is kept
  (`startUncertaintyS`) and trips whose start is unsure by > 4 min are not timed in comparisons.
- Arrival: the trailing run of fixes within 100 m of their centre that also barely moves (mean speed net of
  accuracy < 0.35 m/s, so a slow walk that turns round is not a stay), lasting 3 min at a known place /
  5 min elsewhere. **Dated** to the first fix of that run near its centre. Waiting longer to be sure never
  changes a measured duration.
- Coming back where it left (< 250 m): a loop, kept if the path was ≥ 500 m (walks, runs, errands).
- No fix for 30 min while moving ends the trip at the last fix, excluded from statistics by default.
- A stop shorter than 12 min at an unknown spot followed by more travel is merged into one trip
  (`KnowledgeOps.merge`): a bus stop, a platform, a quick errand.

## Legs and modes (`TripBuilder`)
Intervals between fixes → still / walk / bike / vehicle by speed (net of accuracy) and the activity
reported at that moment; gaps > 90 s at > 4 m/s are a vehicle underground. Blips < 1 min are absorbed; still
next to a vehicle ≥ 1 min is a WAIT leg. Car vs public transport, by evidence a person would use (each one a
`Reason` shown to the user): waited before boarding (+2), underground gaps (+3), transfer (+2), long walk to the
vehicle (+1), vehicle from the door (−2), vehicle stops at OSM stops (+2) / not at stops (−1). ≥ 2 → transit.
A user correction teaches the same-way trips (`KnowledgeOps.setUserMode`, `learnMode`).

## Places
Anchors (user) and learnt places (every trip end creates or joins one; centre drifts towards stays). A
learnt place is "known" from 2 visits. Stays fill a 168-bucket hour-of-week histogram; from it HDYN guesses
home (nights) and work (weekday hours) and asks once.

## Analysis
- Routes = trips between two known places; variants = mode family + path (Jaccard of ~250 m cells ≥ 0.45).
- Head-to-head between variants on **trips that left within ±15 min on the same kind of day** (otherwise all
  pairs): P(faster) and the median difference. "Consistent" = P ≥ 0.75 and ≥ 1 min. Matching matters: a
  route used mostly at rush hour looks slower than it is.
- Insights: faster variant, best departure time split, slow weekday, trend (last 28 days vs the 84 before),
  place guesses. Weekly summary: time moving by mode vs the 8-week average.

## Data
`knowledge.hdyn` (gzipped JSON, defaults omitted; ~500 B per trip) is everything learnt and the backup.
`detector.json` (small, rewritten each step), `journal.jsonl` (the trip in progress, append-only, deleted at
the end). Backup: `HDYN|v1|salt|iv|AES-256-GCM(gzip(BackupPayload))`, key PBKDF2-SHA256 600k from the user's
passphrase; uploaded with the GitHub contents API to the user's private repo (public repos are refused).
