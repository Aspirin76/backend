package tw.edu.survey;

import java.sql.SQLException;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;

import tw.edu.survey.service.FirstSuperAdminBootstrap;

final class BootstrapSuperAdminCommand {
    static final String COMMAND = "bootstrap-super-admin";

    private BootstrapSuperAdminCommand() {
    }

    static int run(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java -jar <backend.jar> bootstrap-super-admin <account>");
            return 2;
        }

        var application = new SpringApplication(SurveyApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (var context = application.run()) {
            var result = context.getBean(FirstSuperAdminBootstrap.class).promote(args[1]);
            System.out.println("BOOTSTRAP_RESULT=" + result.name());
            return result.exitCode();
        } catch (SQLException failure) {
            System.err.println("The bootstrap database operation failed. Check the stored role before retrying.");
            return 1;
        }
    }
}
