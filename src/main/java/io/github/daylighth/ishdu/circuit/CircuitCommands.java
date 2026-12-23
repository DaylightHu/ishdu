package io.github.daylighth.ishdu.circuit;

import io.github.daylighth.ishdu.runtime.DriverRuntime;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.server.command.CommandSource;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.LiteralText;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.registry.Registry;
import org.apache.logging.log4j.LogManager;

import static net.minecraft.command.argument.BlockPosArgumentType.blockPos;
import static net.minecraft.command.argument.BlockPosArgumentType.getBlockPos;
import static net.minecraft.command.argument.IdentifierArgumentType.getIdentifier;
import static net.minecraft.command.argument.IdentifierArgumentType.identifier;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class CircuitCommands {
    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(root("ishdu")
                .then(literal("driver")
                        .then(literal("start").executes(run(ctx -> {
                            Path dir = FabricLoader.getInstance().getGameDir();
                            DriverRuntime.of(ctx.world.getServer()).start(dir, ctx.world);
                            ctx.feedback("Local driver ready / " + dir.resolve("ishdu.session"));
                        })))
                        .then(literal("stop").executes(run(ctx -> {
                            DriverRuntime.of(ctx.world.getServer()).stop();
                            ctx.feedback("Driver stopped / world ticks resumed");
                        }))))
                .then(literal("bind").then(argument("instance", StringArgumentType.word())
                        .executes(run(ctx -> ctx.bind(false)))))
                .then(literal("unbind").then(argument("instance", StringArgumentType.word())
                        .executes(run(CircuitCommands::unbind))))
                .then(literal("save").then(saveName(false))
                        .then(literal("-f").then(saveName(true))))
                .then(literal("load").then(loadName()
                        .then(argument("anchor", blockPos())
                                .executes(run(ctx -> ctx.loadAt(false)))
                                .then(literal("replace").executes(run(ctx -> ctx.loadAt(true))))))));

        // Minecraft consumes the first slash before handing the command to Brigadier.
        dispatcher.register(clipboard("/copy", false));
        dispatcher.register(clipboard("/paste", true));
        dispatcher.register(directionalEdit("/stack", CircuitEditor::stack));
        dispatcher.register(directionalEdit("/move", CircuitEditor::move));
        dispatcher.register(root("/replace").then(blockId("from").then(blockId("to")
                .executes(run(CircuitCommands::replace)))));
        dispatcher.register(root("/undo").executes(run(ctx -> ctx.replay(false))));
        dispatcher.register(root("/redo").executes(run(ctx -> ctx.replay(true))));
        dispatcher.register(position(1));
        dispatcher.register(position(2));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> root(String name) {
        return literal(name).requires(source -> source.hasPermissionLevel(2));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> position(int number) {
        return root("/pos" + number)
                .executes(run(ctx -> ctx.select(number, ctx.here())))
                .then(argument("point", blockPos()).executes(run(ctx -> ctx.select(number, ctx.pos("point")))));
    }

    private static RequiredArgumentBuilder<ServerCommandSource, Identifier> blockId(String name) {
        return argument(name, identifier()).suggests((context, builder) ->
                CommandSource.suggestIdentifiers(Registry.BLOCK.getIds(), builder));
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> saveName(boolean force) {
        return argument("name", StringArgumentType.word())
                .executes(run(ctx -> ctx.saveSelection(null, force)))
                .then(literal("at").then(argument("anchor", blockPos())
                        .executes(run(ctx -> ctx.saveSelection(ctx.pos("anchor"), force)))))
                .then(argument("from", blockPos()).then(argument("to", blockPos())
                        .executes(run(ctx -> ctx.saveRegion(null, force)))
                        .then(argument("anchor", blockPos())
                                .executes(run(ctx -> ctx.saveRegion(ctx.pos("anchor"), force))))));
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> loadName() {
        return argument("name", StringArgumentType.word()).suggests(CircuitCommands::suggestFiles)
                .executes(run(CircuitCommands::loadClipboard));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> clipboard(String name, boolean paste) {
        LiteralArgumentBuilder<ServerCommandSource> command = root(name);
        if (paste) {
            command.then(literal("as").then(argument("instance", StringArgumentType.word())
                    .executes(run(ctx -> ctx.bind(true)))));
        }
        addTarget(command, paste, false);
        LiteralArgumentBuilder<ServerCommandSource> skip = literal("-a");
        addTarget(skip, paste, true);
        return command.then(skip);
    }

    private static void addTarget(LiteralArgumentBuilder<ServerCommandSource> command,
                                  boolean paste, boolean skipAir) {
        command.executes(run(ctx -> ctx.edit(paste, skipAir, ctx.here(), false)));
        RequiredArgumentBuilder<ServerCommandSource, ?> target = argument("anchor", blockPos())
                .executes(run(ctx -> ctx.edit(paste, skipAir, ctx.pos("anchor"), false)));
        if (paste) {
            command.then(literal("replace").executes(run(ctx -> ctx.edit(true, skipAir, ctx.here(), true))));
            target.then(literal("replace").executes(run(ctx -> ctx.edit(true, skipAir, ctx.pos("anchor"), true))));
        }
        command.then(target);
    }

    private static LiteralArgumentBuilder<ServerCommandSource> directionalEdit(String name, DirectionalEdit edit) {
        LiteralArgumentBuilder<ServerCommandSource> command = root(name);
        addDirectionalOptions(command, false, edit);
        LiteralArgumentBuilder<ServerCommandSource> skip = literal("-a");
        addDirectionalOptions(skip, true, edit);
        return command.then(skip);
    }

    private static void addDirectionalOptions(LiteralArgumentBuilder<ServerCommandSource> command,
                                              boolean skipAir, DirectionalEdit edit) {
        addDirections(command, false, skipAir, edit);
        RequiredArgumentBuilder<ServerCommandSource, Integer> count =
                argument("count", IntegerArgumentType.integer(1));
        addDirections(count, true, skipAir, edit);
        command.then(count);
    }

    private static void addDirections(ArgumentBuilder<ServerCommandSource, ?> command,
                                      boolean hasCount, boolean skipAir, DirectionalEdit edit) {
        addDirectionalExecution(command, hasCount, null, skipAir, edit);
        for (Direction direction : Direction.values()) {
            LiteralArgumentBuilder<ServerCommandSource> option = literal(direction.getName());
            addDirectionalExecution(option, hasCount, direction, skipAir, edit);
            command.then(option);
        }
    }

    private static void addDirectionalExecution(ArgumentBuilder<ServerCommandSource, ?> command,
                                                boolean hasCount, Direction direction, boolean skipAir,
                                                DirectionalEdit edit) {
        command.executes(run(ctx -> ctx.editSelection(edit, hasCount, direction, skipAir, false)));
        command.then(literal("replace").executes(run(ctx -> ctx.editSelection(edit, hasCount, direction, skipAir, true))));
    }

    private interface DirectionalEdit {
        String apply(CircuitEditor editor, ServerWorld world, int count, Direction direction, boolean skipAir,
                     boolean replace) throws IOException;
    }

    private static Path directory(ServerCommandSource source) {
        return CircuitFile.directory(source.getMinecraftServer());
    }

    private static CompletableFuture<Suggestions> suggestFiles(CommandContext<ServerCommandSource> context,
                                                               SuggestionsBuilder builder) {
        Path path = directory(context.getSource());
        if (!Files.isDirectory(path)) return builder.buildFuture();
        try (Stream<Path> files = Files.list(path)) {
            return CommandSource.suggestMatching(files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .filter(name -> name.matches("[a-zA-Z0-9_-]{1,64}\\.vxc"))
                    .map(name -> name.substring(0, name.length() - 4)), builder);
        } catch (IOException e) {
            return builder.buildFuture();
        }
    }

    private interface Action {
        void execute(CircuitCommands ctx) throws IOException, CommandSyntaxException;
    }

    private static Command<ServerCommandSource> run(Action action) {
        return context -> {
            ServerCommandSource source = context.getSource();
            try {
                action.execute(new CircuitCommands(context));
                return 1;
            } catch (IOException e) {
                source.sendError(new LiteralText("Ishdu: " + e.getMessage()));
            } catch (RuntimeException e) {
                LogManager.getLogger("ishdu").error("Circuit command failed", e);
                source.sendError(new LiteralText("Ishdu: command failed, see server log"));
            }
            return 0;
        };
    }

    private final CommandContext<ServerCommandSource> context;
    private final ServerCommandSource source;
    private final ServerWorld world;

    private CircuitCommands(CommandContext<ServerCommandSource> context) {
        this.context = context;
        source = context.getSource();
        world = source.getWorld();
    }

    private CircuitEditor editor() throws CommandSyntaxException {
        return CircuitEditor.of(source.getPlayer());
    }

    private BlockPos here() {
        return new BlockPos(source.getPosition());
    }

    private BlockPos pos(String argument) throws CommandSyntaxException {
        return getBlockPos(context, argument);
    }

    private Block block(String argument) throws IOException {
        Identifier id = getIdentifier(context, argument);
        return Registry.BLOCK.getOrEmpty(id).orElseThrow(() -> new IOException("Unknown block: " + id));
    }

    private Path file() throws IOException {
        return CircuitFile.path(directory(source), StringArgumentType.getString(context, "name"));
    }

    private void feedback(String text) {
        source.sendFeedback(new LiteralText(text), false);
    }

    private void select(int number, BlockPos point) throws CommandSyntaxException {
        CircuitEditor.select(source.getPlayer(), world, number, point);
    }

    private void saveRegion(BlockPos anchor, boolean force) throws IOException, CommandSyntaxException {
        save(CircuitEditor.capture(world, pos("from"), pos("to"), anchor), force);
    }

    private void saveSelection(BlockPos anchor, boolean force) throws IOException, CommandSyntaxException {
        save(editor().selection(world, anchor), force);
    }

    private void save(Circuit circuit, boolean force) throws IOException {
        Path path = file();
        CircuitFile.write(path, circuit, force);
        feedback("Saved " + path.getFileName() + " / size " + CircuitEditor.xyz(circuit.size())
                + " / local anchor " + CircuitEditor.xyz(circuit.anchor()));
    }

    private void loadClipboard() throws IOException, CommandSyntaxException {
        Path path = file();
        Circuit circuit = CircuitFile.read(path);
        editor().copy(circuit, false);
        feedback("Loaded " + path.getFileName() + " / size " + CircuitEditor.xyz(circuit.size())
                + " / local anchor " + CircuitEditor.xyz(circuit.anchor()) + " / use //paste");
    }

    private void loadAt(boolean replace) throws IOException, CommandSyntaxException {
        Circuit circuit = CircuitFile.read(file());
        BlockPos anchor = pos("anchor");
        if (source.getEntity() instanceof ServerPlayerEntity) {
            feedback(editor().placeEdit(world, circuit, anchor, false, replace));
        } else {
            feedback(CircuitEditor.place(world, circuit, anchor, false, replace));
        }
    }

    private void edit(boolean paste, boolean skipAir, BlockPos anchor, boolean replace)
            throws IOException, CommandSyntaxException {
        CircuitEditor editor = editor();
        if (paste) {
            feedback(editor.paste(world, anchor, skipAir, replace));
        } else {
            Circuit circuit = editor.selection(world, anchor);
            editor.copy(circuit, skipAir);
            feedback("Copied " + CircuitEditor.xyz(circuit.size()) + " / use //paste");
        }
    }

    private void bind(boolean paste) throws IOException, CommandSyntaxException {
        CircuitInstances instances = DriverRuntime.of(world.getServer()).editInstances();
        String name = StringArgumentType.getString(context, "instance");
        feedback(editor().bind(world, instances, name, paste ? here() : null));
    }

    private void unbind() throws IOException {
        String name = StringArgumentType.getString(context, "instance");
        DriverRuntime.of(world.getServer()).editInstances().remove(name);
        feedback("Unbound " + name + " / blocks unchanged");
    }

    private void replay(boolean redo) throws IOException, CommandSyntaxException {
        feedback(editor().replay(world, redo));
    }

    private void replace() throws IOException, CommandSyntaxException {
        feedback(editor().replace(world, block("from"), block("to")));
    }

    private void editSelection(DirectionalEdit edit, boolean hasCount, Direction direction, boolean skipAir,
                               boolean replace) throws IOException, CommandSyntaxException {
        int count = hasCount ? IntegerArgumentType.getInteger(context, "count") : 1;
        if (direction == null) {
            direction = Direction.getEntityFacingOrder(source.getPlayer())[0];
        }
        feedback(edit.apply(editor(), world, count, direction, skipAir, replace));
    }
}
