package net.minecraft.network.chat;

public interface MutableComponent extends Component {
    MutableComponent append(String value);

    MutableComponent append(Component value);
}
