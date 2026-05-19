package com.example.ghostmesh;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import java.util.List;

public class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.MessageViewHolder> {

    private final List<ChatMessage> messageList;
    private final String currentUsername;

    public ChatAdapter(List<ChatMessage> messageList, String currentUsername) {
        this.messageList = messageList;
        this.currentUsername = currentUsername;
    }

    @Override
    public int getItemViewType(int position) {
        // Mesajın tipine göre (Giden, Gelen, Sistem) hangi tasarımı kullanacağını seçer
        return messageList.get(position).type;
    }

    @NonNull
    @Override
    public MessageViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        View view;

        // Tasarım dosyalarını (XML) seç
        if (viewType == ChatMessage.TYPE_SENT) {
            view = inflater.inflate(R.layout.item_message_sent, parent, false);
        } else if (viewType == ChatMessage.TYPE_RECEIVED) {
            view = inflater.inflate(R.layout.item_message_received, parent, false);
        } else { // TYPE_SYSTEM
            view = inflater.inflate(R.layout.item_message_system, parent, false);
        }
        return new MessageViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull MessageViewHolder holder, int position) {
        ChatMessage message = messageList.get(position);
        holder.bind(message);
    }

    @Override
    public int getItemCount() {
        return messageList.size();
    }

    // Listeye yeni mesaj ekleyip ekranı kaydıran yardımcı fonksiyon
    public void addMessage(ChatMessage message) {
        messageList.add(message);
        notifyItemInserted(messageList.size() - 1);
    }
    
    public void clearMessages() {
        messageList.clear();
        notifyDataSetChanged();
    }

    // Görünüm Tutucu (ViewHolder)
    static class MessageViewHolder extends RecyclerView.ViewHolder {
        TextView textContent, textSender, textTime, textSignal;

        public MessageViewHolder(@NonNull View itemView) {
            super(itemView);
            textContent = itemView.findViewById(R.id.text_message_content);
            textSender = itemView.findViewById(R.id.text_sender_name);
            textTime = itemView.findViewById(R.id.text_timestamp);
            textSignal = itemView.findViewById(R.id.text_signal_strength);
        }

        public void bind(ChatMessage message) {
            if (textContent != null) textContent.setText(message.content);
            if (textTime != null) textTime.setText(message.timestamp);
            
            // Sistem mesajlarında gönderen ismi olmaz
            if (message.type != ChatMessage.TYPE_SYSTEM) {
                if (textSender != null) {
                    textSender.setVisibility(View.VISIBLE);
                    textSender.setText(message.sender);
                }
            } else {
                if (textSender != null) textSender.setVisibility(View.GONE);
            }

            // Sinyal gücü ve Hop sayısı (Sadece gelen mesajlarda)
            if (textSignal != null) {
                if (message.type == ChatMessage.TYPE_RECEIVED) {
                    String signalIcon = getSignalIcon(message.rssi);
                    // TTL mantığına göre hop hesaplama (Varsayılan 3 TTL üzerinden)
                    // Mesajın içeriğinden veya logic'ten hop count çekilebilir, şimdilik RSSI gösteriyoruz.
                    textSignal.setVisibility(View.VISIBLE);
                    textSignal.setText(signalIcon);
                } else {
                    textSignal.setVisibility(View.GONE);
                }
            }
        }

        private String getSignalIcon(int rssi) {
            if (rssi > -60) return "🟢"; // Çok Yakın
            if (rssi > -85) return "🟡"; // Orta
            return "🔴"; // Uzak
        }
    }
}