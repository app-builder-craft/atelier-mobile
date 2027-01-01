package atelier.lint;

import com.android.tools.lint.detector.api.Category;
import com.android.tools.lint.detector.api.ConstantEvaluator;
import com.android.tools.lint.detector.api.Detector;
import com.android.tools.lint.detector.api.Implementation;
import com.android.tools.lint.detector.api.Issue;
import com.android.tools.lint.detector.api.JavaContext;
import com.android.tools.lint.detector.api.Platform;
import com.android.tools.lint.detector.api.Scope;
import com.android.tools.lint.detector.api.Severity;
import com.android.tools.lint.detector.api.SourceCodeScanner;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiParameter;
import java.util.List;
import java.util.Set;
import org.jetbrains.uast.UCallExpression;
import org.jetbrains.uast.UExpression;

public final class TexteCompose extends Detector implements SourceCodeScanner {
    static final Issue ISSUE = Issue.Companion.create(
            "TexteComposeEnDur",
            "Texte Compose en dur",
            "Définissez les textes visibles et les descriptions d’accessibilité dans les ressources.",
            new Implementation(TexteCompose.class, Scope.JAVA_FILE_SCOPE),
            null,
            Category.I18N,
            6,
            Severity.ERROR,
            true,
            null,
            Platform.UNSPECIFIED,
            List.of());

    private static final Set<String> PARAMETRES = Set.of("text", "contentDescription");

    @Override
    public List<String> getApplicableMethodNames() {
        return List.of("Text", "BasicText", "Icon", "Image");
    }

    @Override
    public void visitMethodCall(JavaContext context, UCallExpression node, PsiMethod method) {
        if (method.getContainingClass() == null) {
            return;
        }
        String owner = method.getContainingClass().getQualifiedName();
        if (owner == null || !owner.startsWith("androidx.compose.")) {
            return;
        }
        PsiParameter[] parameters = method.getParameterList().getParameters();
        for (int i = 0; i < parameters.length; i++) {
            if (!PARAMETRES.contains(parameters[i].getName())) {
                continue;
            }
            UExpression argument = node.getArgumentForParameter(i);
            if (argument != null
                    && ConstantEvaluator.evaluate(context, argument) instanceof String texte
                    && !texte.isBlank()) {
                context.report(ISSUE, argument, context.getLocation(argument),
                        "Texte Compose en dur : utilisez stringResource avec une ressource.");
            }
        }
    }
}
