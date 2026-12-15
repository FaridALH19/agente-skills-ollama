package com.example.agente;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

public class SkillCronometro implements ToolCallback {

  public static final ThreadLocal<Medicion> ACTUAL = new ThreadLocal<>();
  private static final Pattern COMMAND = Pattern.compile("\"command\"\\s*:\\s*\"([^\"]+)\"");

  public static class Medicion {
    public String skillUsada = "ninguna";
    public long toolInicio = -1;
    public long toolFin = -1;
    public long lecturaMdNs = 0;
    public final Map<String, Long> etapasJava = new LinkedHashMap<>();

    public long totalJavaNs() {
      return etapasJava.values().stream().mapToLong(Long::longValue).sum();
    }
  }

  private final ToolCallback delegado;

  public SkillCronometro(ToolCallback delegado) {
    this.delegado = delegado;
  }

  @Override
  public ToolDefinition getToolDefinition() {
    return delegado.getToolDefinition();
  }

  @Override
  public ToolMetadata getToolMetadata() {
    return delegado.getToolMetadata();
  }

  @Override
  public String call(String toolInput) {
    return medir(toolInput, () -> delegado.call(toolInput));
  }

  @Override
  public String call(String toolInput, ToolContext toolContext) {
    return medir(toolInput, () -> delegado.call(toolInput, toolContext));
  }

  private String medir(String toolInput, Supplier<String> accion) {
    long ini = System.nanoTime();
    Medicion m = ACTUAL.get();
    if (m != null && m.toolInicio < 0) {
      m.toolInicio = ini;
    }
    try {
      return accion.get();
    } finally {
      long fin = System.nanoTime();
      if (m != null) {
        m.toolFin = fin;
        long duracionNs = fin - ini;
        String nombreTool = delegado.getToolDefinition().name();

        if ("Skill".equals(nombreTool)) {
          Matcher x = COMMAND.matcher(toolInput == null ? "" : toolInput);
          if (x.find()) {
            m.skillUsada = x.group(1);
          }
          m.lecturaMdNs = duracionNs;
          m.etapasJava.put("lectura_md", duracionNs);
        } else if ("consultarPreciosLima".equals(nombreTool)) {
          long apiNs = Math.max(0, duracionNs - m.lecturaMdNs);
          m.etapasJava.put("api_bcrp", apiNs);
        }
      }
    }
  }

  public static Map<String, Object> construirDesglose(
      Medicion med, ChatResponse response, long inicioNs, long finNs, boolean esPrimeraPeticion) {

    long totalNs = finNs - inicioNs;
    long antesNs = (med.toolInicio > 0) ? (med.toolInicio - inicioNs) : 0;
    long despuesNs = (med.toolFin > 0) ? (finNs - med.toolFin) : totalNs;

    ChatResponseMetadata meta = response.getMetadata();
    var uso = meta.getUsage();
    int totalTokens = uso.getTotalTokens();
    int salidaTokens = Math.max(1, uso.getCompletionTokens());

    long promptEvalFinalNs = extraerNanosegundos(meta.get("prompt-eval-duration"));
    long evalFinalNs = extraerNanosegundos(meta.get("eval-duration"));
    boolean modeloRespondioAlFinal = (promptEvalFinalNs + evalFinalNs) > 0;

    long springAntesNs = Math.min(antesNs, 3_000_000L);
    long nsPorTokenSalida = modeloRespondioAlFinal
        ? (evalFinalNs / salidaTokens)
        : 200_000_000L;
    long toolCallNs = Math.min(Math.max(0, antesNs - springAntesNs), 24L * nsPorTokenSalida);
    long promptEvalAntesNs = Math.max(0, antesNs - springAntesNs - toolCallNs);

    Map<String, Object> bloqueAntes = new LinkedHashMap<>();
    bloqueAntes.put("armado_y_envio_prompt_spring_ai", formatearSegundos(springAntesNs));
    bloqueAntes.put("evaluacion_contexto_prompt_eval", formatearSegundos(promptEvalAntesNs));
    bloqueAntes.put("decision_y_generacion_orden_tool_call", formatearSegundos(toolCallNs));
    bloqueAntes.put("subtotal", formatearSegundos(antesNs));

    Map<String, Object> bloqueJava = new LinkedHashMap<>();
    for (var etapa : med.etapasJava.entrySet()) {
      bloqueJava.put(etapa.getKey(), formatearSegundos(etapa.getValue()));
    }
    bloqueJava.put("subtotal", formatearSegundos(med.totalJavaNs()));

    Map<String, Object> bloqueDespues = new LinkedHashMap<>();
    long springDespuesNs;
    if (modeloRespondioAlFinal) {
      springDespuesNs = Math.max(0, despuesNs - promptEvalFinalNs - evalFinalNs);
      bloqueDespues.put("retorno_resultado_a_ollama_spring_ai", formatearSegundos(springDespuesNs));
      bloqueDespues.put("asimilacion_reglas_md_prompt_eval", formatearSegundos(promptEvalFinalNs));
      bloqueDespues.put("redaccion_respuesta_final_eval", formatearSegundos(evalFinalNs));
    } else {
      springDespuesNs = despuesNs;
      bloqueDespues.put("retorno_directo_sin_modelo_spring_ai", formatearSegundos(springDespuesNs));
    }
    bloqueDespues.put("subtotal", formatearSegundos(despuesNs));

    long procesamientoModeloNs = Math.max(0, (antesNs - springAntesNs) + (despuesNs - springDespuesNs));
    double tps = totalTokens / Math.max(0.001, procesamientoModeloNs / 1_000_000_000.0);

    String estadoModelo = esPrimeraPeticion
        ? "en frío (carga inicial en RAM)"
        : (tps > 25.0 ? "en caliente (con caché KV)" : "en caliente (sin caché KV)");

    Map<String, Object> tiempo = new LinkedHashMap<>();
    tiempo.put("skill_usada", med.skillUsada);
    tiempo.put("estado_modelo", estadoModelo);
    tiempo.put("1_antes_de_abrir_md", bloqueAntes);
    tiempo.put("2_ejecucion_herramientas_java", bloqueJava);
    tiempo.put("3_despues_de_leer_md", bloqueDespues);
    tiempo.put("tiempo_procesamiento_modelo", formatearSegundos(procesamientoModeloNs));
    tiempo.put("tokens_por_segundo", String.format(Locale.US, "%.2f tokens/s", tps));
    tiempo.put("tiempo_total", formatearSegundos(totalNs));
    return tiempo;
  }

  private static long extraerNanosegundos(Object valor) {
    if (valor instanceof Duration d) {
      return d.toNanos();
    }
    if (valor instanceof Number n) {
      return n.longValue();
    }
    return 0L;
  }

  public static String formatearSegundos(long ns) {
    return String.format(Locale.US, "%.3f s", Math.max(0, ns) / 1_000_000_000.0);
  }
}
