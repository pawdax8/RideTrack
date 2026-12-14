# RideTrack — Living Spec

## Purpose
RideTrack is a native Android cycling tracker built with Kotlin and Jetpack Compose. The app records GPS rides in a foreground service, shows live riding telemetry, stores ride history locally, supports custom route planning, nearby pitstop discovery, favorites, weather, and APK update checks.

## Current UI direction
- Modern minimalist performance cockpit for every Compose screen.
- Obsidian background surfaces, 1dp structural borders, rounded 16dp cards, and Solar Orange as the single primary accent.
- Glanceable speed typography, uppercase overline labels, high-contrast text, and 48dp+ touch targets.
- Existing tracking, local persistence, map, export, weather, places, favorites, and update logic remain unchanged.

## Key flows
- Dashboard: request location/notification permissions, start/pause/resume/stop a ride, view speed and telemetry, preview active routes, weather, and update status.
- History: inspect saved rides, view route telemetry, delete rides, export share cards, and export route animations.
- Routes: create/edit/delete routes by tapping map points, activate/deactivate a route, and follow it during a ride.
- Places: browse coffee, breakfast, food, and favorites; switch radius; open cycling navigation; save/edit/delete favorite places.
- Weather and updater: cached Open-Meteo forecast and GitHub release checking remain available from the dashboard.

## Data and auth
- Data is stored locally in the app's files directory and cache; there is no account system or login role.
- Ride tracking uses `RideService`, `RideStore`, `GpsTracker`, `RouteLibrary`, `FavoriteStore`, `PlaceFinder`, and `WeatherStore`.