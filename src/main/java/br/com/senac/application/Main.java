package br.com.senac.application;

import br.com.senac.view.javafx.SazonaliseiGuiLauncher;
import br.com.senac.view.web.SazonaliseiWebServer;

/**
 * Ponto de entrada principal (Main) do sistema Sazonalisei.
 * Inicia o servidor Web acessivel e abre a pagina no navegador por padrao,
 * ou abre o terminal interativo ({@code --cli} / {@code --terminal}) ou
 * a interface JavaFX ({@code --javafx} / {@code --gui}).
 */
public class Main {

    public static void main(String[] args) throws Exception {
        if (args != null) {
            for (String arg : args) {
                if ("--cli".equalsIgnoreCase(arg) || "--terminal".equalsIgnoreCase(arg)) {
                    ChatBotTerminal.main(args);
                    return;
                }
                if ("--javafx".equalsIgnoreCase(arg) || "--gui".equalsIgnoreCase(arg)) {
                    SazonaliseiGuiLauncher.main(args);
                    return;
                }
            }
        }
        SazonaliseiWebServer.iniciarEAbrirPagina(args);
    }
}
