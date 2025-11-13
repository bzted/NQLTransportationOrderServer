package es.upm.dit.apsv.NQLTransportationOrderServer.nlq;

import es.upm.dit.apsv.NQLTransportationOrderServer.model.IntentDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

@Component
public class NlpService {

  @Value("${nlq.mode:mock}") private String mode;
  @Value("${nlq.model:gpt-4o-mini}") private String model;
  @Value("${OPENAI_API_KEY:}") private String apiKey;

  private static final Pattern TRUCK_KV = Pattern.compile(
      "(?:truck|cam[ií]on|matr[íi]cula|id)\\s*[:=]?\\s*([A-Za-z0-9-]{3,15})",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  private static final Pattern ES_PLATE = Pattern.compile(
      "\\b([0-9]{4}[- ]?[A-Z]{3})\\b",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  public IntentDto parse(String q) {
    if (!"real".equalsIgnoreCase(mode) || apiKey == null || apiKey.isBlank()) {
      return parseMock(q);
    }
    try { return parseOpenAi(q); } catch (Exception e) { return parseMock(q); }
  }

  // =========================
  // MOCK (reglas mínimas)
  // =========================
  private IntentDto parseMock(String q) {
    String s = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
    IntentDto out = new IntentDto();

    // --- MÉTRICA (conteo) primero, para que no caiga en LIST
    boolean asksCount = s.startsWith("contar") || s.contains(" cuánt") || s.contains(" cuanto")
                     || s.contains(" cuantas") || s.contains(" número") || s.contains(" numero")
                     || s.contains(" cuenta ");
    if (asksCount) {
      out.intent="METRIC";
      if (s.contains("ruta") || s.contains("circul")) out.st = 1;
      if (s.contains("en destino") || s.contains("llegad")) out.st = 0;
      out.format="count";
      return out;
    }

    if (s.contains("ayuda") || s.contains("help")) { out.intent="HELP"; return out; }

    // Detectar truck
    out.truck = detectTruck(q);

    boolean asksToid   = s.contains("toid");
    boolean asksStatus = s.contains("estado") || s.contains("status") || s.contains("st");
    boolean asksOrigin = s.contains("origen") || s.contains("origin");
    boolean asksDst    = s.contains("destino") || s.contains("dst");
    boolean asksLast   = s.contains("última") || s.contains("ultima") || s.contains("last");
    boolean asksLat    = s.contains("lat") || s.contains("latitud");
    boolean asksLon    = s.contains("lon") || s.contains("longitud") || s.contains("long");
    boolean asksDate   = s.contains("fecha") || s.contains("hora") || s.contains("date") || s.contains("momento");

    // READ_ONE si hay truck y NO piden subcampo/meta
    boolean asksSubfield = asksLat || asksLon || asksDate;
    if (out.truck != null && !asksSubfield && !asksStatus && !asksToid) {
      out.intent = "READ_ONE";
      out.format = s.contains("json") ? "json" : "brief";
      return out;
    }

    // FIELD si piden meta (toid/st)
    if (asksToid || asksStatus) {
      out.intent="FIELD";
      out.section="meta";
      out.field = asksToid ? "toid" : "st";
      return out;
    }

    // FIELD si piden origin/dst/last + subcampo y hay truck
    boolean geoField  = (asksOrigin || asksDst || asksLast) && asksSubfield
                        && (out.truck != null && !out.truck.isEmpty());
    if (geoField) {
      out.intent="FIELD";
      if (asksOrigin) out.section="origin";
      else if (asksDst) out.section="dst";
      else out.section="last";
      if (asksLat) out.field="lat";
      else if (asksLon) out.field="long";
      else out.field="date";
      return out;
    }

    // LIST por defecto (con posible filtro de estado)
    out.intent="LIST";
    if (s.contains("en ruta") || s.contains("circul")) out.st = 1;
    if (s.contains("en destino") || s.contains("llegad")) out.st = 0;
    out.format = s.contains("json") ? "json" : "brief";
    return out;
  }

  // ==========================================
  // REAL (OpenAI Responses + JSON Schema)
  // ==========================================
  private IntentDto parseOpenAi(String userQuery) throws Exception {
    ObjectMapper om = new ObjectMapper();

    String schema = "{"
      + "\"type\":\"object\","
      + "\"properties\":{"
      +   "\"intent\":{\"type\":\"string\",\"enum\":[\"READ_ONE\",\"LIST\",\"METRIC\",\"HELP\",\"FIELD\"]},"
      +   "\"truck\":{\"type\":[\"string\",\"null\"]},"
      +   "\"st\":{\"type\":[\"integer\",\"null\"],\"enum\":[0,1]},"
      +   "\"section\":{\"type\":[\"string\",\"null\"],\"enum\":[\"origin\",\"dst\",\"last\",\"meta\"]},"
      +   "\"field\":{\"type\":[\"string\",\"null\"],\"enum\":[\"date\",\"lat\",\"long\",\"toid\",\"truck\",\"st\"]},"
      +   "\"format\":{\"type\":[\"string\",\"null\"],\"enum\":[\"brief\",\"json\",\"count\"]}"
      + "},"
      + "\"required\":[\"intent\"],"
      + "\"allOf\":["
      +   "{"
      +     "\"if\":{\"properties\":{\"intent\":{\"const\":\"FIELD\"}}},"
      +     "\"then\":{"
      +       "\"allOf\":["
      +         "{"
      +           "\"if\":{\"properties\":{\"section\":{\"enum\":[\"origin\",\"dst\",\"last\"]}}},"
      +           "\"then\":{\"required\":[\"truck\",\"section\",\"field\"]}"
      +         "},"
      +         "{"
      +           "\"if\":{\"properties\":{\"section\":{\"const\":\"meta\"},\"field\":{\"enum\":[\"toid\",\"truck\",\"st\"]}}},"
      +           "\"then\":{\"required\":[\"truck\",\"section\",\"field\"]}"
      +         "}"
      +       "]"
      +     "}"
      +   "}"
      + "],"
      + "\"additionalProperties\":false"
      + "}";

    Map<String,Object> responseFormat = new HashMap<>();
    responseFormat.put("type", "json_schema");
    Map<String,Object> jsonSchema = new HashMap<>();
    jsonSchema.put("name", "Intent");
    jsonSchema.put("schema", om.readValue(schema, Map.class));
    jsonSchema.put("strict", Boolean.TRUE);
    responseFormat.put("json_schema", jsonSchema);

    String truckDetected = detectTruck(userQuery);
    String prompt =
        "Eres un parser para TransportationOrder. Devuelve SOLO JSON EXACTO que cumpla el schema.\n"
      + "- Si el usuario pregunta por un campo (FIELD) de origin/dst/last (date/lat/long), truck ES OBLIGATORIO.\n"
      + "- Si NO hay truck y la pregunta es general, usa LIST o METRIC según corresponda.\n"
      + "- Nunca inventes truck. Nunca devuelvas FIELD sin truck.\n"
      + (truckDetected != null ? ("- Truck detectado localmente: " + truckDetected + "\n") : "")
      + "Pregunta: " + (userQuery == null ? "" : userQuery);

    Map<String,Object> payload = new HashMap<>();
    payload.put("model", model);
    payload.put("temperature", 0);
    payload.put("response_format", responseFormat);
    payload.put("input", List.of(Map.of("role","user","content", prompt)));

    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.setBearerAuth(apiKey);
    HttpEntity<Map<String,Object>> req = new HttpEntity<>(payload, headers);

    RestTemplate rt = new RestTemplate();
    String body = rt.postForObject("https://api.openai.com/v1/responses", req, String.class);
    if (body == null) throw new RuntimeException("Respuesta vacía de OpenAI");

    String json = extractFirstJson(body);
    IntentDto intent = om.readValue(json, IntentDto.class);

    // Salvavidas: si el modelo no devolvió truck y la frase lo traía, úsalo
    if ((intent.truck == null || intent.truck.isBlank()) && truckDetected != null) {
      intent.truck = truckDetected;
    }

    // Salvavidas: si FIELD/meta/truck -> READ_ONE
    if ("FIELD".equalsIgnoreCase(intent.intent)
        && "meta".equalsIgnoreCase(safe(intent.section))
        && "truck".equalsIgnoreCase(safe(intent.field))
        && intent.truck != null && !intent.truck.isBlank()) {
      intent.intent = "READ_ONE";
    }

    // Salvavidas: si la pregunta pide conteo, forzar METRIC
    String s = userQuery == null ? "" : userQuery.toLowerCase(Locale.ROOT);
    if (s.startsWith("contar") || s.contains(" cuánt") || s.contains(" cuanto")
        || s.contains(" cuantas") || s.contains(" número") || s.contains(" numero")
        || s.contains(" cuenta ")) {
      intent.intent = "METRIC";
      intent.format = "count";
      if (intent.st == null) {
        if (s.contains("ruta") || s.contains("circul")) intent.st = 1;
        else if (s.contains("en destino") || s.contains("llegad")) intent.st = 0;
      }
    }

    return intent;
  }

  // --------------------------
  // Utilidades privadas
  // --------------------------
  private String detectTruck(String q) {
    if (q == null) return null;
    Matcher m1 = TRUCK_KV.matcher(q);
    if (m1.find()) return normalize(m1.group(1));
    Matcher m2 = ES_PLATE.matcher(q.toUpperCase(Locale.ROOT));
    if (m2.find()) return normalize(m2.group(1));
    return null;
  }

  private String normalize(String raw) {
    if (raw == null) return null;
    return raw.toUpperCase(Locale.ROOT).replace(" ", "").replace("-", "");
  }

  private String extractFirstJson(String s) {
    int start = s.indexOf('{');
    int end = s.lastIndexOf('}');
    if (start >= 0 && end > start) return s.substring(start, end + 1);
    return "{}";
  }

  private String safe(String s){ return s==null? "" : s; }
}

