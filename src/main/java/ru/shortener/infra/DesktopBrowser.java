package ru.shortener.infra;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;
import ru.shortener.core.Browser;
import ru.shortener.core.Problem;

public final class DesktopBrowser implements Browser {
  @Override
  public void checkAvailable() {
    if (GraphicsEnvironment.isHeadless()
        || !Desktop.isDesktopSupported()
        || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
      throw new Problem(
          "Открытие браузера недоступно в этой среде. Запустите CLI в графической сессии. Переход не списан.");
    }
  }

  @Override
  public void browse(URI uri) throws IOException {
    Desktop.getDesktop().browse(uri);
  }
}
