package dev.hinekora.recorder;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The mixin config requires every injection to land, and a miss crashes the
 * game at startup. This reads the recorder's mixin classes as compiled and
 * checks each against the Minecraft classes on the classpath the way Mixin
 * will: the target method exists, the handler's parameters match it, every
 * shadowed or accessed field exists with that type, and the config lists them.
 */
class RecorderMixinTargetsTest {
	private static final String CONFIG = "hinekora.client.mixins.json";
	private static final String PACKAGE = "dev/hinekora/mixin/";
	private static final String CALLBACK = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
	private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
	private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
	private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";
	private static final String ACCESSOR = "Lorg/spongepowered/asm/mixin/gen/Accessor;";

	private static ClassNode load(String internalName) throws IOException {
		try (InputStream in = loader().getResourceAsStream(internalName + ".class")) {
			assertNotNull(in, internalName + " is not on the test classpath");
			ClassNode node = new ClassNode();
			new ClassReader(in).accept(node, ClassReader.SKIP_CODE);
			return node;
		}
	}

	private static ClassLoader loader() {
		return RecorderMixinTargetsTest.class.getClassLoader();
	}

	private static List<String> recorderMixins() throws IOException {
		try (InputStream in = loader().getResourceAsStream(CONFIG)) {
			assertNotNull(in, CONFIG + " is not on the test classpath");
			JsonElement root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			List<String> names = new ArrayList<>();
			root.getAsJsonObject().getAsJsonArray("client").forEach(entry -> names.add(entry.getAsString()));
			return names.stream().filter(name -> name.substring(name.lastIndexOf('.') + 1).startsWith("Recorder"))
					.map(name -> PACKAGE + name.replace('.', '/'))
					.toList();
		}
	}

	private static AnnotationNode annotation(List<AnnotationNode> visible, List<AnnotationNode> invisible, String desc) {
		return Stream.concat(visible == null ? Stream.empty() : visible.stream(),
						invisible == null ? Stream.empty() : invisible.stream())
				.filter(node -> node.desc.equals(desc))
				.findFirst().orElse(null);
	}

	@SuppressWarnings("unchecked")
	private static <T> T value(AnnotationNode node, String key) {
		for (int i = 0; i < node.values.size(); i += 2) {
			if (node.values.get(i).equals(key)) {
				return (T) node.values.get(i + 1);
			}
		}
		return null;
	}

	private static ClassNode target(ClassNode mixin) throws IOException {
		AnnotationNode annotation = annotation(mixin.visibleAnnotations, mixin.invisibleAnnotations, MIXIN);
		assertNotNull(annotation, mixin.name + " has no @Mixin");
		List<Type> targets = value(annotation, "value");
		assertEquals(1, targets.size(), mixin.name + " should target exactly one class");
		return load(targets.getFirst().getInternalName());
	}

	@Test
	void everyRecorderMixinClassIsInTheConfig() throws IOException {
		List<String> listed = recorderMixins();
		assertEquals(7, listed.size(), () -> "listed: " + listed);
		for (String name : listed) {
			load(name); // compiled and present
		}
	}

	@Test
	void everyInjectionLandsOnOneMethodWithMatchingParameters() throws IOException {
		int checked = 0;
		for (String name : recorderMixins()) {
			ClassNode mixin = load(name);
			ClassNode target = target(mixin);
			for (MethodNode handler : mixin.methods) {
				AnnotationNode inject = annotation(handler.visibleAnnotations, handler.invisibleAnnotations, INJECT);
				if (inject == null) {
					continue;
				}
				List<String> selectors = value(inject, "method");
				for (String selector : selectors) {
					int paren = selector.indexOf('(');
					String methodName = paren < 0 ? selector : selector.substring(0, paren);
					String methodDesc = paren < 0 ? null : selector.substring(paren);
					List<MethodNode> matches = target.methods.stream()
							.filter(m -> m.name.equals(methodName) && (methodDesc == null || m.desc.equals(methodDesc)))
							.toList();
					assertEquals(1, matches.size(), () -> name + ": " + selector + " matches " + matches.size()
							+ " methods in " + target.name);
					MethodNode found = matches.getFirst();
					assertEquals(Type.VOID_TYPE, Type.getReturnType(found.desc),
							() -> name + ": handler takes CallbackInfo, so " + selector + " must return void");
					String params = found.desc.substring(0, found.desc.indexOf(')'));
					assertEquals(params + CALLBACK + ")V", handler.desc,
							() -> name + "." + handler.name + " does not match " + target.name + "." + found.name);
					checked++;
				}
			}
		}
		assertEquals(19, checked, "every recorder injection should be checked");
	}

	@Test
	void everyShadowedOrAccessedFieldExistsWithItsType() throws IOException {
		int checked = 0;
		for (String name : recorderMixins()) {
			ClassNode mixin = load(name);
			ClassNode target = target(mixin);
			for (FieldNode field : mixin.fields) {
				if (annotation(field.visibleAnnotations, field.invisibleAnnotations, SHADOW) != null) {
					assertTrue(hasField(target, field.name, field.desc),
							() -> name + ": @Shadow " + field.name + " " + field.desc + " is not in " + target.name);
					checked++;
				}
			}
			for (MethodNode method : mixin.methods) {
				AnnotationNode accessor = annotation(method.visibleAnnotations, method.invisibleAnnotations, ACCESSOR);
				if (accessor == null) {
					continue;
				}
				String fieldName = value(accessor, "value");
				Type[] args = Type.getArgumentTypes(method.desc);
				String fieldDesc = args.length == 0
						? Type.getReturnType(method.desc).getDescriptor() : args[0].getDescriptor();
				assertTrue(hasField(target, fieldName, fieldDesc),
						() -> name + ": @Accessor " + fieldName + " " + fieldDesc + " is not in " + target.name);
				checked++;
			}
		}
		assertFalse(checked < 5, "expected the shadows and accessors to be checked, got " + checked);
	}

	private static boolean hasField(ClassNode target, String name, String desc) {
		return target.fields.stream().anyMatch(f -> f.name.equals(name) && f.desc.equals(desc));
	}
}
