package com.example.agente;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestController
@RequestMapping("/prompt")
public class ChatController {

  private final ChatClient chatClient;
  private final ObjectMapper mapper = new ObjectMapper();
  private static final Logger log = LoggerFactory.getLogger(ChatController.class);

  public ChatController(ChatClient.Builder builder) {
    this.chatClient = builder
        .defaultSystem("""
          Tienes exactamente dos herramientas: Skill y consultarPreciosLima.
          - Si el usuario pide un saludo formal, ejecuta Skill con command="saludo-formal".
          - Si pide una despedida formal, ejecuta Skill con command="despedida-formal".
          - Si pide precios, IPC o inflación de Lima Metropolitana, ejecuta directamente la herramienta consultarPreciosLima.
          - Para cualquier otro tema, ejecuta Skill con command="sin-skill".
          Usa únicamente los nombres exactos Skill y consultarPreciosLima.""")
        .defaultTools(
            SkillsTool.builder().addSkillsDirectory(".claude/skills").build(),
            new PreciosLimaTool())
        .defaultAdvisors(new SimpleLoggerAdvisor())
        .build();
  }

  public record PromptRequest(String input) {}

  @PostMapping("/chat")
  public Map<String, Object> chat(@RequestBody PromptRequest req) {
    long inicio = System.nanoTime();

    var response = chatClient.prompt().user(req.input()).call().chatResponse();

    long ms = (System.nanoTime() - inicio) / 1_000_000;
    double segundos = Math.round(ms / 100.0) / 10.0;
    var uso = response.getMetadata().getUsage();

    log.info("INPUT: \"{}\" | TIEMPO: {} ms ({} s) | TOKENS entrada={} salida={}",
        req.input(), ms, segundos, uso.getPromptTokens(), uso.getCompletionTokens());

    return Map.of(
        "respuesta", response.getResult().getOutput().getText(),
        "tiempo", Map.of("milisegundos", ms, "segundos", segundos),
        "tokens", Map.of(
            "entrada", uso.getPromptTokens(),
            "salida", uso.getCompletionTokens(),
            "total", uso.getTotalTokens()));
  }
}