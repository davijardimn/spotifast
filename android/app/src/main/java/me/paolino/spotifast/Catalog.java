package me.paolino.spotifast;

import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

final class Catalog {
    static final String API = "https://api.spotify.com/v1/";
    static final String RECENT = API + "me/player/recently-played?limit=12";
    static final String LIKED = API + "me/tracks?limit=20";
    static final String ALBUMS = API + "me/albums?limit=20";
    static final String PLAYLISTS = API + "me/playlists?limit=20";

    static String search(String query, String type) {
        return Uri.parse(API + "search").buildUpon().appendQueryParameter("q", query)
                .appendQueryParameter("type", type).appendQueryParameter("limit", "10").build().toString();
    }

    static final class Item {
        final String uri, name, subtitle, artwork, type;

        Item(JSONObject item, String expectedType) {
            uri = item.optString("uri", "");
            name = item.optString("name", "");
            type = item.optString("type", expectedType);
            JSONObject album = item.optJSONObject("album");
            artwork = image(album == null ? item : album);
            JSONArray artists = item.optJSONArray("artists");
            JSONObject owner = item.optJSONObject("owner");
            if (artists != null) {
                List<String> names = new ArrayList<>();
                for (int i = 0; i < artists.length(); i++) {
                    JSONObject artist = artists.optJSONObject(i);
                    if (artist != null && !artist.optString("name").isEmpty()) names.add(artist.optString("name"));
                }
                subtitle = String.join(", ", names);
            } else if (owner != null && !owner.optString("display_name").isEmpty()) {
                subtitle = owner.optString("display_name");
            } else {
                subtitle = type.equals("artist") ? "Artista" : type.equals("playlist") ? "Playlist" : "";
            }
        }
    }

    static String image(JSONObject item) {
        JSONArray images = item.optJSONArray("images");
        JSONObject image = images == null ? null : images.optJSONObject(0);
        return image == null ? "" : image.optString("url", "");
    }

    static final class Page {
        final List<Item> items = new ArrayList<>();
        final String next;

        Page(JSONObject page) {
            next = page.optString("next", "");
            JSONArray rows = page.optJSONArray("items");
            if (rows == null) return;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                JSONObject item = row.optJSONObject("track");
                if (item == null) item = row.optJSONObject("item");
                if (item == null) item = row.optJSONObject("album");
                // Search tracks also contain an album, but are themselves the result.
                if (item == null || row.has("uri")) item = row;
                Item entry = new Item(item, "");
                if (!entry.name.isEmpty() && entry.uri.startsWith("spotify:")) items.add(entry);
            }
        }
    }
}
