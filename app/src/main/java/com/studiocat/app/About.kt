package com.studiocat.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val FEATURES = listOf(
    "المقاطع" to "أضف فيديوهات وصور من الأستوديو، وقصّها وقسّمها ورتّبها، واختر دقتها.",
    "التركيب" to "ضع فيديو أو صورة أو SVGA فوق المقطع، وأزل خلفيتها بالكروما وقطّارة اللون.",
    "التتبع" to "أضف نقاطاً وحرّك الطبقة بإصبعك لتتبع شخص أو شيء.",
    "المؤثرات" to "فلاتر ألوان، ودخوليات، وتقريب واهتزاز وضبابية.",
    "التقريب" to "قرّب بإصبعين على المعاينة لتركّز على شخص أو تفصيل.",
    "الصوت" to "أضف موسيقى، وقصّها، وتحكم بالصوت والتلاشي.",
    "التصدير" to "احفظ عملك فيديو MP4 في الأستوديو بدقة تصل إلى 4K.",
)

@Composable
fun AboutDialog(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("عن ستوديو كات") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("قام بتطوير هذا التطبيق المبرمج مصطفى إيهاب علي، لمساعدة المطورين والمصممين.", fontWeight = FontWeight.Bold)
                Text("ستوديو كات محرر فيديو لصناعة الأفلام القصيرة والتصاميم. يعمل بدون إنترنت، وكل ملفاتك تبقى على هاتفك.")
                FEATURES.forEach { (name, what) ->
                    Column {
                        Text(name, color = Accent, fontWeight = FontWeight.Bold)
                        Text(what, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text("الإصدار " + ltr(BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("حسناً") } },
    )
}
