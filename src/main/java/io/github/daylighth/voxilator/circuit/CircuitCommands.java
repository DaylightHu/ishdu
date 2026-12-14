package io.github.daylighth.voxilator.circuit;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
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
import net.minecraft.server.command.CommandSource;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.LiteralText;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import org.apache.logging.log4j.LogManager;

import static net.minecraft.command.argument.BlockPosArgumentType.blockPos;
import static net.minecraft.command.argument.BlockPosArgumentType.getBlockPos;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class CircuitCommands {
    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(root("voxilator")
                .then(literal("save").then(saveName(false)
                        .then(argument("from", blockPos()).then(argument("to", blockPos())
                                .executes(run(ctx -> ctx.saveRegion(null)))
                                .then(argument("anchor", blockPos())
                                        .executes(run(ctx -> ctx.saveRegion(ctx.pos("anchor")))))))))
                .then(literal("load").then(loadName()
                        .then(argument("anchor", blockPos())
                                .executes(run(ctx -> ctx.loadAt(false)))
                                .then(literal("replace").executes(run(ctx -> ctx.loadAt(true)))))))
                .then(clipboard("copy", false))
                .then(clipboard("paste", true)));

        // Minecraft consumes the first slash before handing the command to Brigadier.
        dispatcher.register(root("/schem")
                .then(literal("save").then(saveName(false)
                        .then(argument("anchor", blockPos())
                                .executes(run(ctx -> ctx.saveSelection(ctx.pos("anchor"), false)))))
                        .then(literal("-f").then(saveName(true)
                                .then(argument("anchor", blockPos())
                                        .executes(run(ctx -> ctx.saveSelection(ctx.pos("anchor"), true)))))))
                .then(literal("load").then(loadName())));
        dispatcher.register(clipboard("/copy", false));
        dispatcher.register(clipboard("/paste", true));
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

    private static RequiredArgumentBuilder<ServerCommandSource, String> saveName(boolean force) {
        return argument("name", StringArgumentType.word())
                .executes(run(ctx -> ctx.saveSelection(null, force)));
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> loadName() {
        return argument("name", StringArgumentType.word()).suggests(CircuitCommands::suggestFiles)
                .executes(run(CircuitCommands::loadClipboard));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> clipboard(String name, boolean paste) {
        LiteralArgumentBuilder<ServerCommandSource> command = root(name);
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

    private static Path directory(ServerCommandSource source) {
        return source.getMinecraftServer().getSavePath(WorldSavePath.ROOT).resolve("voxilator/circuits");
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
                source.sendError(new LiteralText("Voxilator: " + e.getMessage()));
            } catch (RuntimeException e) {
                LogManager.getLogger("voxilator").error("Circuit command failed", e);
                source.sendError(new LiteralText("Voxilator: command failed, see server log"));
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

    private Path file() throws IOException {
        return CircuitFile.path(directory(source), StringArgumentType.getString(context, "name"));
    }

    private void feedback(String text) {
        source.sendFeedback(new LiteralText(text), false);
    }

    private void select(int number, BlockPos point) throws CommandSyntaxException {
        CircuitEditor.select(source.getPlayer(), world, number, point);
    }

    private void saveRegion(BlockPos anchor) throws IOException, CommandSyntaxException {
        save(CircuitEditor.capture(world, pos("from"), pos("to"), anchor), false);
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
        feedback(CircuitEditor.place(world, CircuitFile.read(file()), pos("anchor"), false, replace));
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
}
