import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ClassInheritorsSearch
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFunction

class EntryPointDetector(
    private val project: Project,
    private val moduleName: String,
    private val scope: GlobalSearchScope
) {

    private val entryPointAnnotations = listOf(
        "org.springframework.web.bind.annotation.RestController",
        "org.springframework.web.bind.annotation.Controller",
        "org.springframework.stereotype.Controller",
        "org.springframework.web.bind.annotation.RequestMapping",
        "org.springframework.web.bind.annotation.GetMapping",
        "org.springframework.web.bind.annotation.PostMapping",
        "org.springframework.web.bind.annotation.PutMapping",
        "org.springframework.web.bind.annotation.DeleteMapping",
        "org.springframework.scheduling.annotation.Scheduled",
        "org.springframework.context.event.EventListener",
        "org.springframework.stereotype.Service",
        "org.springframework.stereotype.Component",
        "org.springframework.stereotype.Repository"
    )

    fun detect(): List<EntryPoint> {
        val entryPoints = mutableListOf<EntryPoint>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (psiClass.isInterface || psiClass.isAnnotationType) return@forEach

            entryPoints.addAll(detectClassEntryPoints(psiClass))
        }

        entryPoints.addAll(detectMainMethods(scope))

        return entryPoints.distinctBy { "${it.className}.${it.methodName}" }
    }

    private fun detectClassEntryPoints(psiClass: PsiClass): List<EntryPoint> {
        val entryPoints = mutableListOf<EntryPoint>()

        val classAnnotations = psiClass.annotations.map { it.qualifiedName }
        val isController = classAnnotations.any {
            it?.contains("Controller") == true || it?.contains("RestController") == true
        }
        val isScheduled = classAnnotations.any { it?.contains("Scheduled") == true }
        val isService = classAnnotations.any {
            it?.contains("Service") == true || it?.contains("Component") == true
        }
        val isRepository = classAnnotations.any { it?.contains("Repository") == true }

        psiClass.methods.forEach { method ->
            val methodAnnotations = method.annotations.map { it.qualifiedName }

            val entryType = when {
                methodAnnotations.any { it?.contains("RequestMapping") == true } -> "RequestMapping"
                methodAnnotations.any { it?.contains("GetMapping") == true } -> "GetMapping"
                methodAnnotations.any { it?.contains("PostMapping") == true } -> "PostMapping"
                methodAnnotations.any { it?.contains("PutMapping") == true } -> "PutMapping"
                methodAnnotations.any { it?.contains("DeleteMapping") == true } -> "DeleteMapping"
                methodAnnotations.any { it?.contains("Scheduled") == true } -> "Scheduled"
                methodAnnotations.any { it?.contains("EventListener") == true } -> "EventListener"
                isController && method.isPublic -> "ControllerMethod"
                isService && method.isPublic -> "ServiceMethod"
                else -> null
            }

            if (entryType != null) {
                entryPoints.add(
                    EntryPoint(
                        methodName = method.name,
                        className = psiClass.qualifiedName ?: psiClass.name ?: "",
                        type = entryType,
                        moduleName = moduleName,
                        psiMethod = method
                    )
                )
            }
        }

        return entryPoints
    }

    private fun detectMainMethods(scope: GlobalSearchScope): List<EntryPoint> {
        val entryPoints = mutableListOf<EntryPoint>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            psiClass.methods.forEach { method ->
                if (isMainMethod(method)) {
                    entryPoints.add(
                        EntryPoint(
                            methodName = method.name,
                            className = psiClass.qualifiedName ?: psiClass.name ?: "",
                            type = "main",
                            moduleName = moduleName,
                            psiMethod = method
                        )
                    )
                }
            }
        }

        return entryPoints
    }

    private fun isMainMethod(method: PsiMethod): Boolean {
        if (method.name != "main") return false
        if (!method.isStatic) return false
        if (method.returnType?.presentableText != "void") return false
        val params = method.parameterList.parameters
        if (params.size != 1) return false
        return params[0].type.presentableText.contains("String[]")
    }

    fun checkEntryPoint(method: PsiMethod): Boolean {
        val methodAnnotations = method.annotations.map { it.qualifiedName }
        val classAnnotations = method.containingClass?.annotations?.map { it.qualifiedName } ?: emptyList()

        if (methodAnnotations.any { it in entryPointAnnotations }) return true
        if (classAnnotations.any { it in entryPointAnnotations }) return true

        if (isMainMethod(method)) return true

        return false
    }

    fun getEntryPointType(method: PsiMethod): String {
        val methodAnnotations = method.annotations.map { it.qualifiedName }

        return when {
            methodAnnotations.any { it?.contains("RequestMapping") == true } -> "RequestMapping"
            methodAnnotations.any { it?.contains("GetMapping") == true } -> "GetMapping"
            methodAnnotations.any { it?.contains("PostMapping") == true } -> "PostMapping"
            methodAnnotations.any { it?.contains("PutMapping") == true } -> "PutMapping"
            methodAnnotations.any { it?.contains("DeleteMapping") == true } -> "DeleteMapping"
            methodAnnotations.any { it?.contains("Scheduled") == true } -> "Scheduled"
            methodAnnotations.any { it?.contains("EventListener") == true } -> "EventListener"
            isMainMethod(method) -> "main"
            else -> "Unknown"
        }
    }
}
