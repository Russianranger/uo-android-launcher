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
    void start() { alive++; }
    void close() { alive--; }
}
