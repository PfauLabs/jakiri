package io.pfaulabs.jakiri.rules.bugs.web;

import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/// Tells by its name whether a value has to stay secret.
@UtilityClass
final class SecretNames {
    private static final Pattern SECRET = Pattern.compile(
            "(?:.*(?:[pP]assword|[pP]asswd|Pwd|Secret|SecretKey|PrivateKey|[aA]piKey|AccessToken|RefreshToken|PasswordHash))"
                    + "|password.*Hash|hashedPassword|pwd|salt|secret|secretKey|clientSecret|privateKey|accessToken|refreshToken|jwt");

    /// Names that talk about a secret without holding it: `hasPassword`, `passwordPolicy`.
    private static final Pattern ABOUT = Pattern.compile("(?:is|has|needs|requires|use|must|allow|show)[A-Z].*");

    static boolean isSecret(String name) {
        return SECRET.matcher(name).matches() && !ABOUT.matcher(name).matches();
    }
}
