package io.audiobridge.desktop.session;


import io.netty.channel.Channel;


import java.util.concurrent.ConcurrentHashMap;



public class SessionManager {


    private final ConcurrentHashMap<String,Channel>
            sessions =
            new ConcurrentHashMap<>();




    public void add(
            String id,
            Channel channel
    ){

        sessions.put(
                id,
                channel
        );

    }




    public void remove(
            String id
    ){

        sessions.remove(id);

    }





    public int size(){

        return sessions.size();

    }


}
