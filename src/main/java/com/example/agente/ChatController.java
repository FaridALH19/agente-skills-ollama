package com.example.agente;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;


@RestController
@RequestMapping("/prompt")
public class ChatController {

  private final ChatClient chatClient;
  private final ObjectMapper mapper = new ObjectMapper();
  private final AtomicBoolean primeraPeticion = new AtomicBoolean(true);

  public ChatController(ChatClient.Builder builder) {
    ToolCallback skills = new SkillCronometro(
        SkillsTool.builder().addSkillsDirectory(".claude/skills").build());

    List<ToolCallback> herramientas = new ArrayList<>();
    herramientas.add(skills);

    for (ToolCallback tc : ToolCallbacks.from(new PreciosLimaTool(skills))) {
      herramientas.add(new SkillCronometro(tc));
    }

    this.chatClient = builder
        .defaultSystem("""
            Tienes exactamente dos herramientas: Skill y consultarPreciosLima.
            - Si el usuario pide un saludo formal, ejecuta Skill con command="saludo-formal".
            - Si pide una despedida formal, ejecuta Skill con command="despedida-formal".
            - Si pide precios, IPC o inflación de Lima Metropolitana, ejecuta directamente la herramienta consultarPreciosLima.
            - Para cualquier otro tema, ejecuta Skill con command="sin-skill".
            Usa únicamente los nombres exactos Skill y consultarPreciosLima.""")
        .defaultTools(herramientas.toArray(new ToolCallback[0]))
        .defaultAdvisors(new SimpleLoggerAdvisor())
        .build();
  }

  public record PromptRequest(String input) {

  }

  @PostMapping("/chat")
  public Map<String, Object> chat(@RequestBody PromptRequest req) {
    SkillCronometro.Medicion med = new SkillCronometro.Medicion();
    SkillCronometro.ACTUAL.set(med);

    long inicio = System.nanoTime();
    ChatResponse response;
    try {
      response = chatClient.prompt().user(req.input()).call().chatResponse();
    } finally {
      SkillCronometro.ACTUAL.remove();
    }
    long fin = System.nanoTime();

    Map<String, Object> tiempo = SkillCronometro.construirDesglose(
        med, response, inicio, fin, primeraPeticion.getAndSet(false));

    String rawText = response.getResult().getOutput().getText();
    Object respuestaFormateada;
    try {
      respuestaFormateada = mapper.readTree(rawText);
    } catch (Exception e) {
      respuestaFormateada = rawText;
    }

    var uso = response.getMetadata().getUsage();
    Map<String, Object> resultado = new LinkedHashMap<>();
    resultado.put("respuesta", respuestaFormateada);
    resultado.put("tiempo", tiempo);
    resultado.put("tokens", Map.of(
        "entrada", uso.getPromptTokens(),
        "salida", uso.getCompletionTokens(),
        "total", uso.getTotalTokens()));
    return resultado;
  }
}