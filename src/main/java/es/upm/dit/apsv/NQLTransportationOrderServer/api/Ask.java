package es.upm.dit.apsv.NQLTransportationOrderServer.api;

import es.upm.dit.apsv.NQLTransportationOrderServer.model.IntentDto;
import es.upm.dit.apsv.NQLTransportationOrderServer.model.OrderDto;
import es.upm.dit.apsv.NQLTransportationOrderServer.nlq.NlpService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/ask")
public class Ask {

  private final NlpService nlp;
  private final RestTemplate http = new RestTemplate();

  @Value("${tom.baseUrl:http://localhost:8080}")
  private String tomBaseUrl;

  public Ask(NlpService nlp) { this.nlp = nlp; }

  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
  public Map<String,Object> ask(@RequestBody Map<String,Object> req) {
    String query  = str(req.get("query"));
    // Por defecto devolvemos JSON
    String format = strOr(req.get("format"), "json");

    IntentDto intent = nlp.parse(query);

    // ---------- ATAJO ROBUSTO: si la consulta pide conteo -> devolver count y salir ----------
    if (wantsCount(query)) {
      Integer stWanted = deriveStFromQuery(query); // 1=en ruta, 0=en destino, null=sin filtro
      int count = tomListFiltered(null, stWanted).size();
      return Map.of("data", Map.of(
          "count", count,
          "filter", stWanted == null ? "all" : (stWanted == 1 ? "en_ruta" : "en_destino")
      ));
    }

    // ---------- Salvavidas: si no hay truck pero la frase lo contiene, extraerlo ----------
    if ((intent.truck == null || intent.truck.isBlank()) && query != null) {
      String plate = extractPlate(query);
      if (plate != null) intent.truck = plate;
    }

    // ---------- Salvavidas: si viene FIELD/meta/truck -> tratar como READ_ONE ----------
    if ("FIELD".equalsIgnoreCase(intent.intent)
        && intent.section != null && "meta".equalsIgnoreCase(intent.section)
        && intent.field != null && "truck".equalsIgnoreCase(intent.field)
        && intent.truck != null && !intent.truck.isBlank()) {
      intent.intent = "READ_ONE";
    }

    try {
      switch (safe(intent.intent)) {
        case "FIELD": {
          // Si llega FIELD sin truck -> overview tipo LIST (mejor que devolver error)
          if (isBlank(intent.truck)) {
            Integer stFallback = "dst".equalsIgnoreCase(intent.section) ? 0 : null;
            List<OrderDto> list = tomListFiltered(null, stFallback);
            return listResponse(list, format);
          }

          // FIELD con truck: devolver subcampo solicitado
          OrderDto o = tomFindByTruck(intent.truck);
          if (o == null) return ans("No encontré la orden del camión " + intent.truck + ".");
          String sec = def(intent.section, "last");
          String fld = def(intent.field, "date");
          String value = fieldValue(o, sec, fld);

          if (isJson(format)) {
            return Map.of("data", Map.of(
                "truck", o.truck,
                "section", sec,
                "field", fld,
                "value", value
            ));
          }
          return ans(sectionLabel(sec) + "/" + fld + " = " + value + " (truck " + o.truck + ")");
        }

        case "READ_ONE": {
          if (isBlank(intent.truck)) return ans("Necesito el identificador del camión (truck).");
          OrderDto o = tomFindByTruck(intent.truck);
          if (o == null) return ans("No encontré la orden de transporte para el camión " + intent.truck + ".");
          return readOneResponse(o, format);
        }

        case "METRIC": {
          // Conteo explícito (por si llega aquí)
          List<OrderDto> list = tomListFiltered(intent.truck, intent.st);
          int count = list.size();
          if (isJson(format)) return Map.of("data", Map.of("count", count));
          String suffix = intent.st == null ? "." : (intent.st == 1 ? " en ruta." : " en destino.");
          return ans("Hay " + count + " órdenes" + suffix);
        }

        case "LIST":
        default: {
          List<OrderDto> list = tomListFiltered(intent.truck, intent.st);
          return listResponse(list, format);
        }
      }
    } catch (Exception e) {
      return ans("Error procesando la consulta: " + e.getMessage());
    }
  }

  // ----------------------
  // Cliente TOM embebido
  // ----------------------
  private List<OrderDto> tomFindAll() {
    OrderDto[] arr = http.getForObject(tomBaseUrl + "/transportationorders", OrderDto[].class);
    return Arrays.asList(arr == null ? new OrderDto[0] : arr);
  }

  private OrderDto tomFindByTruck(String truck) {
    return http.getForObject(tomBaseUrl + "/transportationorders/{truck}", OrderDto.class, truck);
  }

  private List<OrderDto> tomListFiltered(String truck, Integer st) {
    return tomFindAll().stream()
        .filter(o -> truck == null || (o.truck != null && o.truck.equalsIgnoreCase(truck)))
        .filter(o -> st == null || o.st == st.intValue())
        .collect(Collectors.toList());
  }

  // -------------
  // Helpers de respuesta
  // -------------
  private Map<String,Object> readOneResponse(OrderDto o, String format) {
    if (isJson(format)) return Map.of("data", o);
    return ans(String.format(
        "toid=%s · truck=%s · origin(%.5f, %.5f @ %s) · dst(%.5f, %.5f @ %s) · last(%.5f, %.5f @ %s) · st=%d",
        o.toid, o.truck,
        o.originLat, o.originLong, epoch(o.originDate),
        o.dstLat, o.dstLong, epoch(o.dstDate),
        o.lastLat, o.lastLong, epoch(o.lastDate),
        o.st
    ));
  }

  private Map<String,Object> listResponse(List<OrderDto> list, String format) {
    if (isJson(format)) return Map.of("data", list);
    if (list.isEmpty()) return ans("No hay coincidencias.");
    String s = list.stream().limit(10).map(o -> String.format(
        "- %s · st=%d · last(%.5f, %.5f @ %s)",
        o.truck, o.st, o.lastLat, o.lastLong, epoch(o.lastDate)
    )).collect(Collectors.joining("\n"));
    if (list.size() > 10) s += "\n… (usa format=json para ver todos)";
    return ans("Coincidencias ("+list.size()+"):\n"+s);
  }

  // -------------
  // Helpers varios
  // -------------
  private static Map<String,Object> ans(String text){ return Map.of("answer", text); }
  private static String epoch(long e){ return Long.toString(e); }
  private static boolean isJson(String f){ return "json".equalsIgnoreCase(f); }
  private static boolean isBlank(String s){ return s==null || s.isBlank(); }
  private static String str(Object o){ return o==null? null : String.valueOf(o); }
  private static String strOr(Object o, String d){ return o==null? d : String.valueOf(o); }
  private static String def(String s, String d){ return isBlank(s)? d : s; }
  private static String safe(String s){ return s==null? "" : s; }

  private static String sectionLabel(String s){
    if ("origin".equalsIgnoreCase(s)) return "Origen";
    if ("dst".equalsIgnoreCase(s))    return "Destino";
    if ("last".equalsIgnoreCase(s))   return "Último";
    if ("meta".equalsIgnoreCase(s))   return "Meta";
    return s;
  }

  private static String fieldValue(OrderDto o, String sec, String fld){
    switch (sec.toLowerCase(Locale.ROOT)) {
      case "origin":
        switch (fld) {
          case "lat":  return Double.toString(o.originLat);
          case "long": return Double.toString(o.originLong);
          default:     return Long.toString(o.originDate);
        }
      case "dst":
        switch (fld) {
          case "lat":  return Double.toString(o.dstLat);
          case "long": return Double.toString(o.dstLong);
          default:     return Long.toString(o.dstDate);
        }
      case "meta":
        switch (fld) {
          case "toid":  return o.toid;
          case "truck": return o.truck;
          case "st":    return Integer.toString(o.st);
          default:      return "Campo no reconocido";
        }
      case "last":
      default:
        switch (fld) {
          case "lat":  return Double.toString(o.lastLat);
          case "long": return Double.toString(o.lastLong);
          default:     return Long.toString(o.lastDate);
        }
    }
  }

  // --- detección robusta de “consulta de conteo” ---
  private boolean wantsCount(String raw) {
    String t = norm(raw);
    // cubre: contar / cuant(o|os|as) / numero / cantidad / conteo
    return t.startsWith("contar")
        || t.contains("cuant")
        || t.contains("numero")
        || t.contains("cantidad")
        || t.contains("conteo");
  }

  private Integer deriveStFromQuery(String raw) {
    String t = norm(raw);
    if (t.contains("ruta") || t.contains("circul")) return 1;
    if (t.contains("en destino") || t.contains("destino") || t.contains("llegad")) return 0;
    return null;
  }

  // Normaliza: minúsculas, sin acentos, sin signos raros, espacios colapsados
  private String norm(String s) {
    if (s == null) return "";
    String t = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "");                 // quita diacríticos
    t = t.toLowerCase(Locale.ROOT)
        .replaceAll("[^\\p{L}\\p{Nd}\\s]", " ")    // quita signos (¿?.,! etc.)
        .replaceAll("\\s+", " ")
        .trim();
    return t;
  }

  // Detectar matrícula española (1234ABC / 1234-ABC / 1234 ABC)
  private String extractPlate(String q) {
    if (q == null) return null;
    Pattern ES_PLATE = Pattern.compile("\\b([0-9]{4}[- ]?[A-Z]{3})\\b",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    Matcher m = ES_PLATE.matcher(q.toUpperCase(Locale.ROOT));
    if (m.find()) return m.group(1).replace(" ", "").replace("-", "");
    return null;
  }
}



