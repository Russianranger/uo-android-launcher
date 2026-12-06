package io.github.russianranger.trasc;
import java.io.File;
import org.json.JSONObject;
final class ClientRuntime {
    boolean alive = true;
    boolean companionEnabled = true;
    boolean companionVitals = true;
    String companionPage = "map", companionSession = "00112233445566778899aabbccddeeff";
    final File run = new File("."), client = new File(".");
    boolean alive() { return alive; }
}
final class CompanionReader {
    interface Listener { void update(JSONObject data, String reason); }
    static int alive;
    CompanionReader(File dir, String session, Listener listener) {}
    long requestItem(JSONObject snapshot, String action, long itemId, long destination, int amount) { return 1; }
    void start() { alive++; }
    void close() { alive--; }
}
