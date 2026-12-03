package ru.shortener;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import ru.shortener.core.Problem;
import ru.shortener.core.Shortener;
import ru.shortener.infra.AppConfig;
import ru.shortener.infra.CleanupWorker;
import ru.shortener.infra.DesktopBrowser;
import ru.shortener.infra.JsonStore;
import ru.shortener.ui.Cli;

/** Composition root: infrastructure is wired here, dependencies point towards core. */
public final class Main {
  private Main() {}

  @SuppressWarnings("try") // The cleanup resource is owned solely for its lifecycle.
  public static void main(String[] args) {
    PrintWriter out =
        new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
    PrintWriter err =
        new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true);
    if (args.length == 1 && args[0].equals("--help")) {
      out.println(
          "Запуск: java -jar target/url-shortener.jar [--config путь.properties]\n" + Cli.HELP);
      return;
    }
    if (args.length != 0 && !(args.length == 2 && args[0].equals("--config"))) {
      err.println("Запуск: java -jar target/url-shortener.jar [--config путь.properties]");
      System.exit(2);
    }
    try {
      AppConfig config =
          AppConfig.load(Path.of(args.length == 2 ? args[1] : "config/application.properties"));
      try (JsonStore store = new JsonStore(config.storageFile())) {
        Shortener service =
            new Shortener(store, config.policy(), Clock.systemUTC(), new DesktopBrowser());
        Cli cli = new Cli(service, out);
        service.sweep();
        try (CleanupWorker worker =
            new CleanupWorker(config.cleanupInterval(), cli::tick, cli::backgroundError)) {
          cli.run(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)));
        }
      }
    } catch (Problem | IOException | IllegalArgumentException e) {
      err.println("Ошибка запуска/работы: " + e.getMessage());
      System.exit(1);
    }
  }
}
