package com.example.agente;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.web.client.RestClient;

public class PreciosLimaTool {

  private static final String URL =
      "https://estadisticas.bcrp.gob.pe/estadisticas/series/api/PN01288PM/json";

  private final ObjectMapper mapper = new ObjectMapper();
  private final ToolCallback skillsTool; // 2. Campo agregado


  public PreciosLimaTool(ToolCallback skillsTool) {
    this.skillsTool = skillsTool;
  }

  public record PeriodoBcrp(String name, List<String> values) {}

  @Tool(
      name = "consultarPreciosLima",
      description = "Obtiene los 60 registros históricos del índice de precios (IPC) de Lima Metropolitana desde el BCRP.",
      returnDirect = true)
  public Map<String, Object> consultarPreciosLima() {
    skillsTool.call("{\"command\":\"precios-lima\"}");

    try {
      byte[] bytes = RestClient.create().get().uri(URL).retrieve().body(byte[].class);
      String raw = new String(bytes, StandardCharsets.UTF_8).trim();

      if (raw.startsWith("(") && raw.endsWith(")")) {
        raw = raw.substring(1, raw.length() - 1).trim();
      }

      JsonNode root = mapper.readTree(raw);
      JsonNode configNode = root.path("config");
      JsonNode periodsNode = root.path("periods");

      List<PeriodoBcrp> periodos = new ArrayList<>();
      for (JsonNode p : periodsNode) {
        String name = p.path("name").asText();
        List<String> values = new ArrayList<>();
        for (JsonNode v : p.path("values")) {
          values.add(v.asText());
        }
        periodos.add(new PeriodoBcrp(name, values));
      }

      Map<String, Object> salida = new LinkedHashMap<>();
      salida.put("mensaje", "Acá están los registros de Lima Metropolitana");
      salida.put("config", mapper.convertValue(configNode, Map.class));
      salida.put("periods", periodos);
      return salida;
    } catch (Exception e) {
      return Map.of("error", "No pude obtener los datos del BCRP: " + e.getMessage());
    }
  }
}

