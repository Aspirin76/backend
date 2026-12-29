package tw.edu.survey;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class SurveyApplication {
    public static void main(String[] args) {
        if (args.length > 0 && BootstrapSuperAdminCommand.COMMAND.equals(args[0])) {
            System.exit(BootstrapSuperAdminCommand.run(args));
            return;
        }
        SpringApplication.run(SurveyApplication.class, args);
    }
}
